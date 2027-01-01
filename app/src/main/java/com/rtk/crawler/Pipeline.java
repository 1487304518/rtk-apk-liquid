package com.rtk.crawler;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

class Pipeline {
    private static final String[] META_KEYS = {
            "packageName", "md5", "sha1", "apkKey", "apkmd5", "versionName", "versionCode",
            "sourceName", "varName", "sourceDescription", "sourceSize", "needCoin",
            "hasPassword", "sourceLogo", "typeName", "lang", "nickname", "face", "uid", "addtime"
    };

    final Context ctx;
    final Db db;
    final Api api;
    final StopFlag stop;

    // 从软天空实时同步的「当前账号已发布作品」索引
    private boolean remoteIndexLoaded = false;
    private final Set<String> remoteWorkIds = new HashSet<>();
    private final Set<String> remoteMd5 = new HashSet<>();
    private final Set<String> remoteSha1 = new HashSet<>();
    private final Set<String> remotePkgVer = new HashSet<>();
    private final Set<String> remoteTitleExact = new HashSet<>();

    Pipeline(Context ctx, Db db, Api api, StopFlag stop) {
        this.ctx = ctx;
        this.db = db;
        this.api = api;
        this.stop = stop;
    }

    void run(int followPages, boolean publish, boolean dryRun) throws Exception {
        run(followPages, publish, dryRun, Cfg.MAX_PUBLISH_PER_DAY, "");
    }

    void run(int followPages, boolean publish, boolean dryRun,
             int maxPublishPerDay, String skipKeywordsRaw) throws Exception {
        int pubCap = maxPublishPerDay > 0 ? maxPublishPerDay : Cfg.MAX_PUBLISH_PER_DAY;
        List<String> skipKeywords = parseKeywords(skipKeywordsRaw);
        Logger.log("任务开始：关注 UP 动态 " + followPages + " 页，发布=" + publish
                + "，上限=" + pubCap + "，关键词过滤=" + skipKeywords.size() + " 个");
        loadRemotePublishedIndex();
        int published = 0, downloaded = 0, duplicate = 0, skip = 0, failed = 0;
        boolean any = false;
        for (int page = 1; page <= followPages; page++) {
            stop.check();
            JSONArray works;
            try {
                works = api.fetchMoments(page);
            } catch (RateLimitException e) {
                throw e;
            } catch (Exception e) {
                Logger.log("关注 UP 动态第 " + page + " 页失败：" + e.getMessage());
                failed++;
                break;
            }
            Logger.log("关注 UP 动态 第" + page + "页：" + works.length() + " 条");
            if (works.length() == 0) break;
            any = true;
            for (int i = 0; i < works.length(); i++) {
                stop.check();
                if (publish && db.quotaGet("publish") >= pubCap) {
                    Logger.log("已达本次设定上限（" + pubCap + "），转为只下载");
                    publish = false;
                }
                JSONObject work = works.optJSONObject(i);
                if (work == null) continue;
                Logger.log("处理作品 " + work.optString("id") + " " + work.optString("varName")
                        + "（UP主 " + work.optString("nickname") + "）");
                try {
                    String r = processWork(work, publish, dryRun, pubCap, skipKeywords);
                    if ("published".equals(r)) published++;
                    else if ("duplicate".equals(r)) duplicate++;
                    else if ("downloaded".equals(r)) downloaded++;
                    else if ("skip".equals(r)) skip++;
                    else failed++;
                } catch (RateLimitException e) {
                    throw e;
                } catch (ApiException e) {
                    Logger.log("作品 " + work.optString("id") + " 失败：" + e.getMessage());
                    failed++;
                } catch (Exception e) {
                    Logger.log("作品 " + work.optString("id") + " 异常：" + describe(e));
                    failed++;
                }
                if (i + 1 < works.length() || page < followPages) {
                    Util.pace(800, 2000);
                }
            }
        }
        if (!any) Logger.log("关注 UP 动态为空，结束");
        Logger.log("任务结束：发布 " + published + "，下载 " + downloaded + "，重复 " + duplicate
                + "，跳过 " + skip + "，失败 " + failed + "；" + db.stats());
    }

    private String processWork(JSONObject rec, boolean publish, boolean dryRun,
                               int maxPublishPerDay, List<String> skipKeywords) throws Exception {
        String id = s(rec, "id");
        String uid = s(rec, "uid");
        if (id.isEmpty()) return "skip";
        String author = s(rec, "nickname");
        String title = firstNonEmpty(s(rec, "varName"), s(rec, "sourceName"));
        String text = firstNonEmpty(s(rec, "sourceDescription"), s(rec, "sourceName"), title);
        JSONObject meta = metaFrom(rec);
        JSONArray images = new JSONArray();
        JSONArray files = new JSONArray();
        JSONArray recPics = rec.optJSONArray("sourcePic");
        if (recPics != null) {
            for (int i = 0; i < recPics.length(); i++) {
                String u = recPics.optString(i, "");
                if (!u.isEmpty()) images.put(u);
            }
        }
        String recSourcePath = s(rec, "sourcePath");
        if (!recSourcePath.isEmpty()) files.put(recSourcePath);

        String sourceKey = uid + ":" + id;
        long rowId = db.upsertWork(sourceKey, id, uid, author, title, text, images, files, meta);
        JSONObject row = db.getWork(rowId);
        if (row == null) return "skip";
        String status = row.optString("status", "new");
        if ("no_media".equals(status) || "skipped".equals(status)) {
            return "skip";
        }
        String localPid = row.optString("publish_id", "");
        if ("published".equals(status)) {
            if (!remoteIndexLoaded) return "skip";
            if ((!localPid.isEmpty() && remoteWorkIds.contains(localPid))
                    || isPublishedOnRemote(meta, title)) {
                return "skip";
            }
            Logger.log("软天空未检测到该作品（可能已删除），允许重新搬运 " + sourceKey);
        } else if ("duplicate".equals(status)) {
            // 以前的本地重复标记可能存在误判，每次运行都重新以软天空为准核对
            Logger.log("重新从软天空核对之前标为重复的作品 " + sourceKey);
        }

        String matchedKw = findMatchedKeyword(skipKeywords, title, text, s(meta, "packageName"));
        if (matchedKw != null) {
            db.setStatus(rowId, "skipped", "命中过滤词：" + matchedKw, null);
            Logger.log("命中过滤词「" + matchedKw + "」，跳过 " + sourceKey);
            return "skip";
        }

        // 以软天空站内当前账号已发布作品列表为准查重（不再仅凭本地旧台账误拦）
        if (movedBefore(meta, title)) {
            db.setStatus(rowId, "duplicate", "软天空已发布", null);
            Logger.log("软天空已发布，跳过 " + sourceKey);
            return "duplicate";
        }

        if (row.optInt("detail_fetched", 0) == 0) {
            try {
                JSONObject d = api.fetchDetail(id);
                if (d != null) {
                    title = firstNonEmpty(s(d, "varName"), s(d, "sourceName"), title);
                    text = firstNonEmpty(s(d, "sourceDescription"), s(d, "sourceName"), text);
                    JSONArray pics = d.optJSONArray("sourcePic");
                    if (pics != null && pics.length() > 0) {
                        JSONArray fresh = new JSONArray();
                        for (int i = 0; i < pics.length(); i++) {
                            String u = pics.optString(i, "");
                            if (!u.isEmpty()) fresh.put(u);
                        }
                        images = fresh;
                    }
                    JSONArray freshFiles = new JSONArray();
                    String sp = s(d, "sourcePath");
                    if (!sp.isEmpty()) freshFiles.put(sp);
                    JSONArray ups = d.optJSONArray("upSourcePathList");
                    if (ups != null) {
                        for (int i = 0; i < ups.length(); i++) {
                            JSONObject o = ups.optJSONObject(i);
                            if (o == null) continue;
                            String u = o.optString("url", "");
                            if (!u.isEmpty()) freshFiles.put(u);
                        }
                    }
                    if (freshFiles.length() > 0) files = freshFiles;
                    meta = mergeMeta(meta, metaFrom(d));
                    if (movedBefore(meta, title)) {
                        db.setDetail(rowId, title, text, images, files, meta);
                        db.setStatus(rowId, "duplicate", "软天空已发布", null);
                        Logger.log("软天空已发布，跳过 " + sourceKey);
                        return "duplicate";
                    }
                    db.setDetail(rowId, title, text, images, files, meta);
                    row = db.getWork(rowId);
                    Logger.log("详情已取：图 " + images.length() + " 张，简介 " + text.length() + " 字");
                }
            } catch (RateLimitException e) {
                throw e;
            } catch (Exception e) {
                Logger.log("详情失败 " + id + "：" + e.getMessage());
            }
        }

        // 只搬资源帖（带 APK 的 UP）；社区帖/纯图文帖跳过。
        if (!isResourcePost(meta, files)) {
            db.setStatus(rowId, "skipped", "非资源/社区帖", null);
            Logger.log("非资源或社区帖，跳过 " + sourceKey);
            return "skip";
        }
        double declaredMb = parseSizeMb(s(meta, "sourceSize"));
        if (declaredMb > Cfg.MAX_APK_BYTES / (1024 * 1024)) {
            db.setStatus(rowId, "skipped", "APK 超过200MB", null);
            Logger.log("APK 超过 200MB（" + s(meta, "sourceSize") + "），跳过 " + sourceKey);
            return "skip";
        }

        List<Db.Media> media = db.mediaByWork(rowId);
        boolean triedApkDownload = false;
        if (media.isEmpty()) {
            File dir = new File(new File(ctx.getFilesDir(), "media"), String.valueOf(rowId));
            dir.mkdirs();
            int dupImages = 0;

            JSONArray farr = new JSONArray(row.optString("files_json", "[]"));
            if (farr.length() > 0) {
                triedApkDownload = true;
                String apkUrl = farr.optString(0);
                File apkFile = new File(dir, "source.apk");
                if (!apkFile.isFile() || apkFile.length() == 0) {
                    checkDownloadQuota();
                    try {
                        api.download(apkUrl, apkFile);
                        db.quotaInc("download");
                    } catch (RateLimitException e) {
                        throw e;
                    } catch (Exception e) {
                        Logger.log("APK 下载失败 " + id + "：" + e.getMessage());
                        apkFile.delete();
                    }
                }
                if (apkFile.isFile() && apkFile.length() > Cfg.MAX_APK_BYTES) {
                    apkFile.delete();
                    db.setStatus(rowId, "skipped", "APK 超过200MB", null);
                    Logger.log("APK 超过 200MB，跳过 " + sourceKey);
                    return "skip";
                }
                if (apkFile.isFile() && apkFile.length() > 0) {
                    String sha = Crypto.sha256Hex(apkFile);
                    if (!remoteIndexLoaded && db.hasPublishedSha(sha, "file", rowId)) {
                        apkFile.delete();
                        db.setStatus(rowId, "duplicate", "APK 重复", null);
                        Logger.log("重复（已发布APK相同） " + sourceKey);
                        return "duplicate";
                    }
                    db.addMedia(rowId, "file", apkUrl, apkFile.getAbsolutePath(), sha, null, "downloaded");
                    db.setApk(rowId, apkFile.getAbsolutePath());
                }
            }

            JSONArray iarr = new JSONArray(row.optString("images_json", "[]"));
            int limit = Math.min(iarr.length(), Cfg.MAX_IMAGES_PER_WORK);
            for (int i = 0; i < limit; i++) {
                stop.check();
                String url = iarr.optString(i);
                File dest = new File(dir, String.format(Locale.US, "%02d.jpg", i));
                if (!dest.isFile() || dest.length() == 0) {
                    checkDownloadQuota();
                    try {
                        api.download(url, dest);
                        db.quotaInc("download");
                    } catch (RateLimitException e) {
                        throw e;
                    } catch (Exception e) {
                        Logger.log("图片下载失败 " + id + "：" + e.getMessage());
                        dest.delete();
                        continue;
                    }
                }
                if (!Util.isUsableImage(dest)) {
                    dest.delete();
                    continue;
                }
                String sha = Crypto.sha256Hex(dest);
                if (db.hasPublishedSha(sha, "image", rowId)) {
                    dupImages++;
                    dest.delete();
                    continue;
                }
                String sig = Util.imageSignature(dest);
                if (Util.nearDuplicate(sig, db.publishedPhashes(rowId), Cfg.PHASH_THRESHOLD)) {
                    dupImages++;
                    dest.delete();
                    continue;
                }
                db.addMedia(rowId, "image", url, dest.getAbsolutePath(), sha, sig, "downloaded");
            }

            media = db.mediaByWork(rowId);
            if (media.isEmpty()) {
                db.setStatus(rowId, dupImages > 0 ? "duplicate" : "failed", "无可用媒体", null);
                Logger.log((dupImages > 0 ? "重复（图片） " : "无可用媒体 ") + sourceKey);
                return dupImages > 0 ? "duplicate" : "failed";
            }
            db.setStatus(rowId, "downloaded", null, null);
            row = db.getWork(rowId);
        }

        // A work that carries an APK stays failed until that APK is on disk.
        // Even when images survived from an earlier run, retry the APK here.
        boolean hasApkMedia = false;
        for (Db.Media m : media) {
            if ("file".equals(m.kind)) { hasApkMedia = true; break; }
        }
        if (!hasApkMedia && !triedApkDownload) {
            JSONArray farr = new JSONArray(row.optString("files_json", "[]"));
            if (farr.length() > 0) {
                File apkFile = new File(new File(new File(ctx.getFilesDir(), "media"),
                        String.valueOf(rowId)), "source.apk");
                if (!apkFile.isFile() || apkFile.length() == 0) {
                    checkDownloadQuota();
                    try {
                        api.download(farr.optString(0), apkFile);
                        db.quotaInc("download");
                    } catch (RateLimitException e) {
                        throw e;
                    } catch (Exception e) {
                        Logger.log("APK 补下载失败 " + id + "：" + e.getMessage());
                        apkFile.delete();
                    }
                }
                if (apkFile.isFile() && apkFile.length() > Cfg.MAX_APK_BYTES) {
                    apkFile.delete();
                    db.setStatus(rowId, "skipped", "APK 超过200MB", null);
                    Logger.log("APK 超过 200MB，跳过 " + sourceKey);
                    return "skip";
                }
                if (apkFile.isFile() && apkFile.length() > 0) {
                    String sha = Crypto.sha256Hex(apkFile);
                    if (!remoteIndexLoaded && db.hasPublishedSha(sha, "file", rowId)) {
                        apkFile.delete();
                        db.setStatus(rowId, "duplicate", "APK 重复", null);
                        Logger.log("重复（已发布APK相同） " + sourceKey);
                        return "duplicate";
                    }
                    db.addMedia(rowId, "file", farr.optString(0), apkFile.getAbsolutePath(), sha, null, "downloaded");
                    db.setApk(rowId, apkFile.getAbsolutePath());
                    hasApkMedia = true;
                    media = db.mediaByWork(rowId);
                    row = db.getWork(rowId);
                }
            }
        }
        if (!hasApkMedia) {
            db.setStatus(rowId, "failed", "APK 缺失", null);
            Logger.log("APK 缺失，跳过发布 " + sourceKey);
            return "failed";
        }

        if (publish && !dryRun) {
            return publishWork(rowId, row, media, title, text, meta, maxPublishPerDay);
        }
        Logger.log("已下载 " + sourceKey + "（媒体 " + media.size() + "）");
        return "downloaded";
    }

    private String publishWork(long rowId, JSONObject row, List<Db.Media> media,
                               String title, String text, JSONObject meta,
                               int maxPublishPerDay) throws Exception {
        if (db.quotaGet("publish") >= maxPublishPerDay) {
            throw new ApiException("今日发布额度已达上限（" + maxPublishPerDay + "）");
        }

        int totalImages = 0;
        for (Db.Media m : media) {
            if ("image".equals(m.kind)) totalImages++;
        }
        List<String> pics = new ArrayList<>();
        for (Db.Media m : media) {
            stop.check();
            if (!"image".equals(m.kind)) continue;
            if (m.uploadedUrl != null && !m.uploadedUrl.isEmpty()) {
                pics.add(m.uploadedUrl);
                continue;
            }
            File src = new File(m.path);
            if (!src.isFile()) {
                Logger.log("图片缺失 " + m.path);
                continue;
            }
            File up = new File(src.getParentFile(), src.getName().replace(".jpg", "") + "_up.jpg");
            try {
                Util.reencode(src, up, Cfg.MAX_SIDE, Cfg.JPEG_QUALITY);
            } catch (Exception e) {
                Logger.log("重编码失败，改用原图：" + e.getMessage());
                up = src;
            }
            String rel;
            try {
                rel = api.uploadImage(up);
            } finally {
                if (!up.equals(src)) up.delete();
            }
            db.setMediaUploaded(m.id, rel);
            db.quotaInc("upload");
            pics.add(rel);
            Logger.log("图片已上传 " + pics.size() + "/" + totalImages);
        }

        JSONObject apkInfo = null;
        String apkUp = row.optString("apk_upload_json", "");
        if (!apkUp.isEmpty()) {
            try { apkInfo = new JSONObject(apkUp); } catch (Exception ignored) {}
        }
        if (apkInfo == null) {
            String apkPath = row.optString("apk_path", "");
            if (!apkPath.isEmpty() && new File(apkPath).isFile()) {
                File apkFile = new File(apkPath);
                Logger.log("开始上传 APK（" + (apkFile.length() / (1024 * 1024)) + "MB）");
                apkInfo = api.uploadApk(apkFile, s(meta, "packageName"));
                db.setApkUpload(rowId, apkInfo);
                db.quotaInc("upload");
                Logger.log("APK 上传完成");
            }
        }
        if (apkInfo == null) {
            String note = "APK 上传信息缺失，跳过发布";
            db.setStatus(rowId, "failed", note, null);
            throw new ApiException(note + ": " + row.optString("source_key"));
        }

        String sourcePath = apkInfo != null ? s(apkInfo, "sourcePath") : s(meta, "sourcePath");
        String varName = firstNonEmpty(s(meta, "varName"), title);
        String apkmd5 = firstNonEmpty(
                pick(apkInfo, meta, "apkmd5", "md5"),
                pick(apkInfo, meta, "apkKey", "md5"));
        String md5 = pick(apkInfo, meta, "md5", "md5");
        String sha256 = pick(apkInfo, meta, "sha256", "sha256");
        String sha1 = pick(apkInfo, meta, "sha1", "sha1");
        String sourceLogo = pick(apkInfo, meta, "sourceLogo", "sourceLogo");
        if ("error".equalsIgnoreCase(sourceLogo) || sourceLogo.isEmpty()
                || "none".equalsIgnoreCase(sourceLogo)) {
            sourceLogo = relPath(s(meta, "sourceLogo"));
        } else {
            sourceLogo = relPath(sourceLogo);
        }
        String apkKey = firstNonEmpty(
                apkInfo == null ? "" : s(apkInfo, "apkKey"),
                apkmd5);
        Object apkSecTrans = apkInfo == null ? null : apkInfo.opt("apkSecTrans");
        Object apkType = apkInfo == null ? null : apkInfo.opt("apkType");
        String apkJsonData = "";
        if (apkInfo != null) {
            String raw = apkInfo.optString("apkJsonData", "");
            apkJsonData = raw.isEmpty() ? apkInfo.toString() : raw;
        }

        String titleLine = title.split("\n", 2)[0];
        if (titleLine.length() > 60) titleLine = titleLine.substring(0, 60);
        LinkedHashMap<String, String> form = new LinkedHashMap<>();
        form.put("uid", api.uid);
        form.put("token", api.token);
        form.put("mid", "1");
        form.put("source", "up");
        form.put("title", titleLine);
        form.put("content", text);
        form.put("sourceName", firstNonEmpty(pick(apkInfo, meta, "sourceName", "sourceName"), title));
        form.put("sourceDescription", text);
        form.put("sourceSize", pick(apkInfo, meta, "sourceSize", "sourceSize"));
        form.put("md5", md5);
        form.put("apkmd5", apkmd5);
        // App 用 "|" 连接相对路径，不是 JSON 数组
        StringBuilder picJoin = new StringBuilder();
        for (String pic : pics) {
            if (picJoin.length() > 0) picJoin.append('|');
            picJoin.append(pic);
        }
        form.put("sourcePic", picJoin.toString());
        form.put("versionName", pick(apkInfo, meta, "versionName", "versionName"));
        form.put("versionCode", pick(apkInfo, meta, "versionCode", "versionCode"));
        form.put("otherVersion", firstNonEmpty(pick(apkInfo, meta, "otherVersion", "packageName"), s(meta, "packageName")));
        form.put("packageName", pick(apkInfo, meta, "packageName", "packageName"));
        form.put("varName", varName);
        form.put("sourcePath", sourcePath);
        form.put("sourceCharacteristic", s(meta, "sourceCharacteristic"));
        form.put("deviceName", Cfg.DEVICE_NAME);
        form.put("sha256", sha256);
        form.put("sha1", sha1);
        form.put("sourceLogo", sourceLogo);
        form.put("permission", pick(apkInfo, meta, "permission", "permission"));
        form.put("targetVersion", pick(apkInfo, meta, "targetVersion", "targetVersion"));
        form.put("sdkVersion", pick(apkInfo, meta, "sdkVersion", "sdkVersion"));
        form.put("apkJsonData", apkJsonData);
        form.put("apkKey", apkKey);
        form.put("apkType", apkType == null || "null".equals(String.valueOf(apkType)) ? "1" : String.valueOf(apkType));
        form.put("apkSecTrans", apkSecTrans == null || "null".equals(String.valueOf(apkSecTrans)) ? "0" : String.valueOf(apkSecTrans));
        form.put("type", apkType == null || "null".equals(String.valueOf(apkType)) ? "1" : String.valueOf(apkType));
        form.put("tags", Cfg.TAGS);
        form.put("os_version", Cfg.OS_VERSION);
        form.put("pid", "");
        form.put("display_mode", "2");
        form.put("diN", Cfg.DEVICE_ID);
        form.put("viewPermissions", "0");
        form.put("family_id", "0");
        form.put("needCoin", "0");

        Logger.log("提交发布…");
        JSONObject resp = api.publishForm(form);
        if (resp.optInt("code", -1) != 0) {
            String note = "发布失败: " + Api.head(resp.toString());
            db.setStatus(rowId, "failed", note, null);
            throw new ApiException(note);
        }
        String pid = "";
        JSONObject data = resp.optJSONObject("data");
        if (data != null) {
            pid = data.optString("sid", "");
            if (pid.isEmpty()) pid = data.optString("id", "");
        }
        db.setStatus(rowId, "published", null, pid);
        db.quotaInc("publish");
        rememberRemotePublished(pid, meta, apkInfo, title);
        rememberMoved(row.optString("source_key"), meta, apkInfo, text);
        cleanupWorkFiles(rowId, media, row.optString("apk_path", ""));
        Logger.log("已发布 " + row.optString("source_key") + " ID=" + pid);
        return "published";
    }

    /** 发布完成后立即删除本地已下载的 APK、截图及临时目录，避免占用手机存储空间。 */
    private void cleanupWorkFiles(long rowId, List<Db.Media> media, String apkPath) {
        int removed = 0;
        if (media != null) {
            for (Db.Media m : media) {
                if (m.path != null && !m.path.isEmpty()) {
                    File f = new File(m.path);
                    if (f.exists() && f.delete()) removed++;
                }
            }
        }
        if (apkPath != null && !apkPath.isEmpty()) {
            File apk = new File(apkPath);
            if (apk.exists() && apk.delete()) removed++;
        }
        File dir = new File(new File(ctx.getFilesDir(), "media"), String.valueOf(rowId));
        if (dir.isDirectory()) {
            removed += deleteRecursively(dir);
        }
        db.markWorkMediaDeleted(rowId);
        Logger.log("已自动清理本地文件（" + removed + " 项）");
    }

    private static int deleteRecursively(File target) {
        int count = 0;
        if (target == null || !target.exists()) return 0;
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children != null) {
                for (File child : children) {
                    count += deleteRecursively(child);
                }
            }
        }
        if (target.delete()) count++;
        return count;
    }

    // ---------- 搬运识别 ----------

    /** 启动时从软天空拉取当前账号已发布的 UP 作品列表，作为是否已发布的唯一权威来源。 */
    private void loadRemotePublishedIndex() {
        remoteIndexLoaded = false;
        remoteWorkIds.clear();
        remoteMd5.clear();
        remoteSha1.clear();
        remotePkgVer.clear();
        remoteTitleExact.clear();
        if (api.uid == null || api.uid.isEmpty()) {
            Logger.log("缺少账号 uid，跳过软天空已发布列表同步");
            return;
        }
        int total = 0;
        try {
            for (int page = 1; page <= Cfg.MAX_SELF_PAGES; page++) {
                stop.check();
                JSONArray list = api.fetchUserWorks(api.uid, page);
                if (list == null || list.length() == 0) break;
                int added = 0;
                for (int i = 0; i < list.length(); i++) {
                    JSONObject item = list.optJSONObject(i);
                    if (item == null) continue;
                    String wid = firstNonEmpty(s(item, "id"), s(item, "sid"));
                    if (!wid.isEmpty() && !remoteWorkIds.add(wid)) {
                        // 服务端忽略分页返回重复页时立即停止
                        continue;
                    }
                    added++;
                    total++;
                    indexRemoteRecord(item);
                }
                if (added == 0 || list.length() < 10) break;
            }
            remoteIndexLoaded = true;
            Logger.log("已从软天空同步自己已发布作品 " + total + " 条"
                    + "（md5=" + remoteMd5.size()
                    + "，sha1=" + remoteSha1.size()
                    + "，包名+版本=" + remotePkgVer.size() + "）");
        } catch (RateLimitException e) {
            Logger.log("同步软天空已发布列表触发限流，本次暂跳过远程查重：" + e.getMessage());
        } catch (Exception e) {
            Logger.log("同步软天空已发布列表失败，本次暂跳过远程查重（默认放行避免误拦）：" + e.getMessage());
        }
    }

    private void indexRemoteRecord(JSONObject item) {
        String md5 = s(item, "md5").toLowerCase(Locale.US);
        String sha1 = s(item, "sha1").toLowerCase(Locale.US);
        String pkg = s(item, "packageName").toLowerCase(Locale.US);
        String ver = s(item, "versionCode");
        String title = firstNonEmpty(s(item, "varName"), s(item, "sourceName"));
        if (!md5.isEmpty()) remoteMd5.add(md5);
        if (!sha1.isEmpty()) remoteSha1.add(sha1);
        if (!pkg.isEmpty() && !ver.isEmpty()) remotePkgVer.add(pkg + "|" + ver);
        if (!title.isEmpty()) remoteTitleExact.add(title.trim());
    }

    private void rememberRemotePublished(String pid, JSONObject meta, JSONObject apkInfo, String title) {
        if (pid != null && !pid.isEmpty()) remoteWorkIds.add(pid);
        String md5 = firstNonEmpty(apkInfo == null ? "" : s(apkInfo, "md5"), s(meta, "md5")).toLowerCase(Locale.US);
        String sha1 = firstNonEmpty(apkInfo == null ? "" : s(apkInfo, "sha1"), s(meta, "sha1")).toLowerCase(Locale.US);
        String pkg = firstNonEmpty(apkInfo == null ? "" : s(apkInfo, "packageName"), s(meta, "packageName")).toLowerCase(Locale.US);
        String ver = firstNonEmpty(apkInfo == null ? "" : s(apkInfo, "versionCode"), s(meta, "versionCode"));
        String name = firstNonEmpty(s(meta, "varName"), title == null ? "" : title).trim();
        if (!md5.isEmpty()) remoteMd5.add(md5);
        if (!sha1.isEmpty()) remoteSha1.add(sha1);
        if (!pkg.isEmpty() && !ver.isEmpty()) remotePkgVer.add(pkg + "|" + ver);
        if (!name.isEmpty()) remoteTitleExact.add(name);
    }

    /** 精确对比软天空站内已发布作品：仅在 md5、sha1 或「包名+版本号」一致时判重。 */
    private boolean isPublishedOnRemote(JSONObject meta, String title) {
        String md5 = s(meta, "md5").toLowerCase(Locale.US);
        String sha1 = s(meta, "sha1").toLowerCase(Locale.US);
        String pkg = s(meta, "packageName").toLowerCase(Locale.US);
        String ver = s(meta, "versionCode");
        if (!md5.isEmpty() && remoteMd5.contains(md5)) return true;
        if (!sha1.isEmpty() && remoteSha1.contains(sha1)) return true;
        if (!pkg.isEmpty() && !ver.isEmpty() && remotePkgVer.contains(pkg + "|" + ver)) return true;
        // 仅当完全没有指纹字段时，才用完整标题全等兜底
        if (md5.isEmpty() && sha1.isEmpty() && (pkg.isEmpty() || ver.isEmpty())) {
            String t = firstNonEmpty(s(meta, "varName"), title == null ? "" : title).trim();
            if (!t.isEmpty() && remoteTitleExact.contains(t)) return true;
        }
        return false;
    }

    /** 已发布检测：优先以软天空站内实时列表为准；同步失败时默认放行避免误拦。 */
    private boolean movedBefore(JSONObject meta, String title) {
        if (remoteIndexLoaded) {
            return isPublishedOnRemote(meta, title);
        }
        return false;
    }

    /** 资源帖判定：必须带 APK 文件；社区帖、纯图文帖一律不搬。 */
    private static boolean isResourcePost(JSONObject meta, JSONArray files) {
        String typeName = s(meta, "typeName");
        if (typeName.contains("社区") || typeName.contains("帖子")) return false;
        String pkg = s(meta, "packageName");
        if (pkg.isEmpty()) return false;
        if (files == null) return false;
        for (int i = 0; i < files.length(); i++) {
            String u = files.optString(i, "").toLowerCase(Locale.US);
            if (u.endsWith(".apk") || u.contains("downbag")) return true;
        }
        return false;
    }

    private void rememberMoved(String sourceKey, JSONObject meta, JSONObject apkInfo, String text) {
        String md5 = firstNonEmpty(apkInfo == null ? "" : s(apkInfo, "md5"), s(meta, "md5"));
        String sha1 = firstNonEmpty(apkInfo == null ? "" : s(apkInfo, "sha1"), s(meta, "sha1"));
        String sha256 = apkInfo == null ? "" : s(apkInfo, "sha256");
        String pkg = firstNonEmpty(apkInfo == null ? "" : s(apkInfo, "packageName"), s(meta, "packageName"));
        String ver = firstNonEmpty(apkInfo == null ? "" : s(apkInfo, "versionCode"), s(meta, "versionCode"));
        db.ledgerAdd("apk_md5", md5, sourceKey);
        db.ledgerAdd("apk_sha1", sha1, sourceKey);
        db.ledgerAdd("apk_sha256", sha256, sourceKey);
        if (!pkg.isEmpty() && !ver.isEmpty()) db.ledgerAdd("pkg_ver", pkg + "|" + ver, sourceKey);
        db.ledgerAdd("source_key", sourceKey, sourceKey);
        db.ledgerAdd("text_hash", Crypto.md5Hex((text == null ? "" : text).replaceAll("\\s+", " ").trim()), sourceKey);
    }

    /** 解析 "8.31MB" / "1.2GB" / "900 MB" 这样的体积字符串，返回 MB；解析不了返回 -1。 */
    private static double parseSizeMb(String text) {
        if (text == null) return -1;
        String t = text.trim().toUpperCase(Locale.US).replace(" ", "");
        try {
            double v;
            if (t.endsWith("GB") || t.endsWith("G")) {
                v = Double.parseDouble(t.replaceAll("[^0-9.]", "")) * 1024;
            } else if (t.endsWith("MB") || t.endsWith("M")) {
                v = Double.parseDouble(t.replaceAll("[^0-9.]", ""));
            } else if (t.endsWith("KB") || t.endsWith("K")) {
                v = Double.parseDouble(t.replaceAll("[^0-9.]", "")) / 1024;
            } else if (t.endsWith("B")) {
                v = Double.parseDouble(t.replaceAll("[^0-9.]", "")) / (1024 * 1024);
            } else {
                v = Double.parseDouble(t.replaceAll("[^0-9.]", "")) / (1024 * 1024);
            }
            return v;
        } catch (Exception e) {
            return -1;
        }
    }

    /** 服务端会自行拼接图床域名，这里只传相对路径。 */
    private static String relPath(String url) {
        if (url == null) return "";
        int i = url.indexOf("file/");
        if (i >= 0) return url.substring(i);
        i = url.indexOf("upload");
        if (i >= 0) return url.substring(i);
        return url;
    }

    // ---------- helpers ----------

    private void checkDownloadQuota() throws ApiException {
        if (db.quotaGet("download") >= Cfg.MAX_DOWNLOAD_PER_DAY) {
            throw new ApiException("今日下载额度用完");
        }
    }

    private static JSONObject metaFrom(JSONObject rec) {
        JSONObject m = new JSONObject();
        for (String key : META_KEYS) {
            Object v = rec.opt(key);
            if (v == null || v == JSONObject.NULL) continue;
            try { m.put(key, v); } catch (Exception ignored) {}
        }
        String sp = s(rec, "sourcePath");
        if (!sp.isEmpty()) {
            try { m.put("sourcePath", sp); } catch (Exception ignored) {}
        }
        return m;
    }

    private static JSONObject mergeMeta(JSONObject a, JSONObject b) {
        JSONObject out = new JSONObject();
        try {
            java.util.Iterator<String> it = a.keys();
            while (it.hasNext()) { String k = it.next(); out.put(k, a.opt(k)); }
            it = b.keys();
            while (it.hasNext()) { String k = it.next(); Object v = b.opt(k); if (v != null && v != JSONObject.NULL) out.put(k, v); }
        } catch (Exception ignored) {}
        return out;
    }

    private static String pick(JSONObject apk, JSONObject meta, String apkKey, String metaKey) {
        if (apk != null) {
            Object v = apk.opt(apkKey);
            if (v != null && v != JSONObject.NULL) {
                String sv = String.valueOf(v).trim();
                if (!sv.isEmpty() && !"null".equalsIgnoreCase(sv) && !"none".equalsIgnoreCase(sv)) {
                    return sv;
                }
            }
        }
        String mv = meta.optString(metaKey, "").trim();
        return "null".equalsIgnoreCase(mv) || "none".equalsIgnoreCase(mv) ? "" : mv;
    }

    static String s(JSONObject o, String key) {
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) return "";
        String str = String.valueOf(v).trim();
        return "null".equals(str) ? "" : str;
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (v != null && !v.isEmpty()) return v;
        }
        return "";
    }

    private static List<String> parseKeywords(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) return out;
        for (String part : raw.replace('，', ',').split(",")) {
            String k = part.trim().toLowerCase(Locale.US);
            if (!k.isEmpty()) out.add(k);
        }
        return out;
    }

    private static String findMatchedKeyword(List<String> keywords, String... fields) {
        if (keywords == null || keywords.isEmpty()) return null;
        for (String kw : keywords) {
            for (String f : fields) {
                if (f != null && f.toLowerCase(Locale.US).contains(kw)) return kw;
            }
        }
        return null;
    }

    static String describe(Throwable t) {
        String msg = t.getMessage();
        return msg == null ? t.getClass().getSimpleName() : t.getClass().getSimpleName() + ": " + msg;
    }
}
