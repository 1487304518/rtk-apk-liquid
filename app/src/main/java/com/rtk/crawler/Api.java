package com.rtk.crawler;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;

class ApiException extends Exception {
    ApiException(String message) { super(message); }
}

class RateLimitException extends ApiException {
    RateLimitException(String message) { super(message); }
}

class AuthException extends ApiException {
    AuthException(String message) { super(message); }
}

final class StopFlag {
    volatile boolean stop;

    void check() throws ApiException {
        if (stop) throw new ApiException("已停止");
    }
}

class Api {
    final Db db;
    final StopFlag stop;
    String uid = "";
    String token = "";
    String level = "1";
    String proxy = "";
    private long cooldownUntil = -1;

    Api(Db db, StopFlag stop) {
        this.db = db;
        this.stop = stop;
        String raw = db.kvGet("account");
        if (raw != null && !raw.isEmpty()) {
            try {
                JSONObject o = new JSONObject(raw);
                uid = o.optString("uid", "");
                token = o.optString("token", "");
                level = o.optString("level", "1");
            } catch (Exception ignored) {}
        }
    }

    void setProxy(String value) {
        proxy = value == null ? "" : value.trim();
    }

    // ---------- login ----------

    JSONObject login(String account, String password) throws Exception {
        LinkedHashMap<String, String> extra = new LinkedHashMap<>();
        String upsw = Crypto.md5Hex(password);
        extra.put("uname", account);
        extra.put("upsw", upsw);
        extra.put("device_id", Cfg.DEVICE_ID);
        extra.put("device_name", Cfg.DEVICE_NAME);
        extra.put("client_id", "1");
        JSONObject payload = get(Cfg.BASE, "/member/loginVerify", extra, false, false, false,
                "uname=" + account,
                "upsw=" + upsw,
                "device_id=" + Cfg.DEVICE_ID,
                "device_name=" + Cfg.DEVICE_NAME);
        String newUid = String.valueOf(payload.optJSONObject("data") == null ? "" : payload.optJSONObject("data").opt("uid"));
        String newToken = payload.optJSONObject("data") == null ? "" : payload.optJSONObject("data").optString("token", "");
        if (newUid.isEmpty() || "null".equals(newUid) || newToken.isEmpty()) {
            throw new AuthException("登录响应缺少 uid/token");
        }
        uid = newUid;
        token = newToken;
        JSONObject data = payload.optJSONObject("data");
        if (data != null && !data.optString("level", "").isEmpty()) level = data.optString("level", "1");
        JSONObject acc = new JSONObject();
        acc.put("uid", uid);
        acc.put("token", token);
        acc.put("level", level);
        db.kvSet("account", acc.toString());
        return acc;
    }

    // ---------- crawl ----------

    List<String[]> fetchFollows(int page) throws Exception {
        LinkedHashMap<String, String> extra = new LinkedHashMap<>();
        extra.put("page", String.valueOf(page));
        extra.put("limit", String.valueOf(Cfg.FOLLOWS_PAGE_LIMIT));
        extra.put("fans", uid);
        JSONObject payload = get(Cfg.BASE, "/members/followsList", extra, true, false, true,
                "uid=" + uid, "fans=" + uid);
        JSONArray data = dataArray(payload);
        List<String[]> users = new ArrayList<>();
        if (data == null) return users;
        for (int i = 0; i < data.length(); i++) {
            JSONObject u = data.optJSONObject(i);
            if (u == null) continue;
            String id = u.optString("uid", "");
            if (id.isEmpty()) id = u.optString("id", "");
            if (id.isEmpty()) id = u.optString("fans", "");
            String name = u.optString("nickname", u.optString("username", ""));
            if (id.isEmpty() || id.equals(uid)) continue;
            users.add(new String[]{id, name});
        }
        return users;
    }

    /** 首页「关注 → UP 动态」：关注的人发布的 UP 资源列表（带简介/截图需再拉详情）。 */
    JSONArray fetchMoments(int page) throws Exception {
        LinkedHashMap<String, String> extra = new LinkedHashMap<>();
        extra.put("page", String.valueOf(page));
        extra.put("limit", "10");
        JSONObject payload = get(Cfg.API2_BASE, "/user/my-moments/up", extra, true, true, true,
                "uid=" + uid, "token=" + token);
        JSONArray data = dataArray(payload);
        return data == null ? new JSONArray() : data;
    }

    JSONArray fetchUserWorks(String targetUid, int page) throws Exception {
        LinkedHashMap<String, String> extra = new LinkedHashMap<>();
        extra.put("tuid", targetUid);
        extra.put("page", String.valueOf(page));
        JSONObject payload = get(Cfg.API2_BASE, "/user/up/list", extra, true, true, true,
                "tuid=" + targetUid);
        JSONArray data = dataArray(payload);
        return data == null ? new JSONArray() : data;
    }

    private static JSONArray dataArray(JSONObject payload) {
        JSONArray data = payload.optJSONArray("data");
        if (data != null) return data;
        JSONObject inner = payload.optJSONObject("data");
        if (inner != null) {
            JSONArray list = inner.optJSONArray("list");
            if (list != null) return list;
            list = inner.optJSONArray("data");
            if (list != null) return list;
        }
        return null;
    }

    JSONObject fetchDetail(String sid) throws Exception {
        LinkedHashMap<String, String> extra = new LinkedHashMap<>();
        extra.put("sid", sid);
        extra.put("di", Cfg.DI);
        extra.put("isCheck", "0");
        JSONObject payload = get(Cfg.API2_BASE, "/up/detail", extra, true, true, true,
                "sid=" + sid, "di=" + Cfg.DI);
        return payload.optJSONObject("data");
    }

    // ---------- media ----------

    void download(String url, File dest) throws Exception {
        IOException last = null;
        File tmp = new File(dest.getParentFile(), dest.getName() + ".part");
        dest.getParentFile().mkdirs();
        for (int attempt = 0; attempt <= Cfg.MAX_RETRIES; attempt++) {
            stop.check();
            checkCooldown();
            Util.pace(Cfg.DOWN_MIN_DELAY, Cfg.DOWN_MAX_DELAY);
            stop.check();
            HttpURLConnection conn = null;
            boolean apk = url.toLowerCase(Locale.US).contains(".apk")
                    || url.toLowerCase(Locale.US).contains("downbag");
            long limit = apk ? Cfg.MAX_APK_BYTES : Cfg.MAX_DOWNLOAD_BYTES;
            try {
                conn = open(new URL(url));
                conn.setConnectTimeout(20000);
                conn.setReadTimeout(30000);
                conn.setRequestProperty("User-Agent", Cfg.UA);
                int status = conn.getResponseCode();
                if (status < 400) {
                    long declared = conn.getContentLengthLong();
                    if (declared > limit) {
                        throw new IOException(apk ? "APK 超过 200MB" : "文件超过大小上限");
                    }
                }
                if (status == 429) {
                    setCooldown("下载 HTTP 429");
                    throw new RateLimitException("下载 HTTP 429");
                }
                if (status == 401 || status == 403) throw new AuthException("下载 HTTP " + status);
                if (status >= 400) throw new IOException("下载 HTTP " + status);
                long total = 0;
                try (InputStream in = conn.getInputStream();
                     FileOutputStream out = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[1 << 16];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        total += n;
                        if (total > limit) throw new IOException(apk ? "APK 超过 200MB" : "文件超过大小上限");
                        out.write(buf, 0, n);
                    }
                }
                saveTemp(tmp, dest);
                return;
            } catch (RateLimitException | AuthException e) {
                throw e;
            } catch (IOException e) {
                last = e;
                tmp.delete();
                if (attempt < Cfg.MAX_RETRIES) backoff(attempt);
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        throw new ApiException("下载失败: " + (last == null ? "?" : last.getMessage()));
    }

    String uploadImage(File file) throws Exception {
        stop.check();
        byte[] data = readAll(file);
        String filename = "Screenshot_" + System.currentTimeMillis() + "_"
                + Crypto.md5Hex(data).substring(0, 16) + ".jpg.jpg";
        LinkedHashMap<String, String> fields = new LinkedHashMap<>();
        fields.put("channel", Cfg.CHANNEL);
        fields.put("version", Cfg.VERSION);
        fields.put("api_level", Cfg.API_LEVEL);
        fields.put("phone_model", Crypto.unicodeLiteral(Cfg.PHONE_MODEL));
        fields.put("type", "toUp");
        fields.put("uid", uid);
        fields.put("token", token);
        fields.put("level", level);
        String boundary = "----rtk" + Crypto.randomHex(8);
        byte[] body = multipartBody(boundary, "upfile[]", filename,
                "application/octet-stream", data, fields);
        String text = postMultipart(Cfg.UPLOAD, body, boundary);
        JSONObject resp = new JSONObject(text);
        if (resp.optInt("code", -1) != 0) throw new ApiException("图片上传失败: " + head(resp.toString()));
        JSONObject path = resp.optJSONObject("path");
        String pic = path == null ? "" : path.optString("pic", "");
        if (pic.isEmpty()) throw new ApiException("图片上传响应缺少 path.pic");
        return pic;
    }

    /**
     * The App splits the APK into 2 MB chunks: file_data + file_upid/file_total/
     * file_name/file_index/file_md5/packageName. Only the last chunk's response
     * carries apkJsonData.
     */
    JSONObject uploadApk(File file, String packageName) throws Exception {
        long size = file.length();
        if (size <= 0) throw new ApiException("APK 为空");
        String md5 = Crypto.md5Hex(file);
        String filename = "uid" + uid + "_" + System.currentTimeMillis() + ".apk";
        int chunkSize = Cfg.UPLOAD_CHUNK;
        int total = (int) ((size + chunkSize - 1) / chunkSize);
        JSONObject info = null;
        try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
            for (int index = 1; index <= total; index++) {
                stop.check();
                int want = (int) Math.min((long) chunkSize, size - (long) (index - 1) * chunkSize);
                byte[] buf = new byte[want];
                int read = 0;
                while (read < want) {
                    int n = in.read(buf, read, want - read);
                    if (n < 0) break;
                    read += n;
                }
                if (read != want) throw new ApiException("APK 读取不完整");
                LinkedHashMap<String, String> fields = new LinkedHashMap<>();
                fields.put("file_upid", uid);
                fields.put("file_total", String.valueOf(total));
                fields.put("file_name", filename);
                fields.put("file_index", String.valueOf(index));
                fields.put("file_md5", md5);
                fields.put("packageName", packageName == null ? "" : packageName);
                String boundary = "----rtk" + Crypto.randomHex(8);
                byte[] body = multipartBody(boundary, "file_data", filename,
                        "application/octet-stream", buf, fields);
                boolean last = index == total;
                stop.check();
                String text = postMultipart(Cfg.APK_UPLOAD, body, boundary);
                if (last && text.trim().isEmpty()) {
                    stop.check();
                    text = postMultipart(Cfg.APK_UPLOAD, body, boundary);
                }
                if (text.trim().startsWith("{")) {
                    JSONObject resp = new JSONObject(text);
                    if (resp.optInt("code", -1) != 0) {
                        throw new ApiException("APK 上传失败: " + head(resp.toString()));
                    }
                    // 顶层的 packageName/versionName/md5/sha1/sha256 才是全量字段，
                    // apkJsonData 里的同名 JSON 只是其中一部分。
                    JSONObject parsed = resp;
                    String raw = resp.optString("apkJsonData", "");
                    if (!raw.isEmpty()) {
                        try {
                            JSONObject inner = new JSONObject(raw);
                            java.util.Iterator<String> it = inner.keys();
                            while (it.hasNext()) {
                                String k = it.next();
                                if (parsed.opt(k) == null || parsed.optString(k, "").isEmpty()) {
                                    parsed.put(k, inner.opt(k));
                                }
                            }
                        } catch (Exception ignored) {}
                    }
                    String sp = parsed.optString("sourcePath", "");
                    if (!sp.isEmpty()) {
                        info = parsed;
                    } else if (last) {
                        throw new ApiException("APK 上传响应缺少 sourcePath");
                    }
                } else if (last) {
                    throw new ApiException("APK 最后一片没有返回结果");
                }
            }
        }
        if (info == null) throw new ApiException("APK 上传未返回结果");
        return info;
    }

    private static byte[] multipartBody(String boundary, String field, String filename,
                                       String mime, byte[] data,
                                       LinkedHashMap<String, String> fields) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(data.length + 2048);
        String fileHead = "--" + boundary + "\r\n" +
                "Content-Disposition: form-data; name=\"" + field + "\"; filename=\"" + filename + "\"\r\n" +
                "Content-Type: " + mime + "\r\nContent-Length: " + data.length + "\r\n\r\n";
        bos.write(fileHead.getBytes(StandardCharsets.UTF_8));
        bos.write(data);
        bos.write("\r\n".getBytes(StandardCharsets.UTF_8));
        if (fields != null) {
            for (Map.Entry<String, String> e : fields.entrySet()) {
                String value = e.getValue() == null ? "" : e.getValue();
                String part = "--" + boundary + "\r\n" +
                        "Content-Disposition: form-data; name=\"" + e.getKey() + "\"\r\n" +
                        "Content-Length: " + value.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n" +
                        value + "\r\n";
                bos.write(part.getBytes(StandardCharsets.UTF_8));
            }
        }
        bos.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return bos.toByteArray();
    }

    private String postMultipart(String url, byte[] body, String boundary) throws Exception {
        Exception last = null;
        for (int attempt = 0; attempt <= Cfg.MAX_RETRIES; attempt++) {
            stop.check();
            checkCooldown();
            Util.pace(Cfg.UP_MIN_DELAY, Cfg.UP_MAX_DELAY);
            stop.check();
            HttpURLConnection conn = null;
            try {
                conn = open(new URL(url));
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(30000);
                conn.setReadTimeout(120000);
                conn.setRequestProperty("User-Agent", Cfg.UA);
                conn.setRequestProperty("Accept-Encoding", "gzip");
                conn.setRequestProperty("Connection", "Keep-Alive");
                conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(body.length);
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(body);
                }
                int status = conn.getResponseCode();
                if (status == 429) {
                    setCooldown("上传 HTTP 429");
                    throw new RateLimitException("上传 HTTP 429");
                }
                if (status == 401 || status == 403) throw new AuthException("上传 HTTP " + status);
                if (status >= 400) throw new IOException("上传 HTTP " + status);
                return readText(conn, conn.getInputStream());
            } catch (RateLimitException | AuthException e) {
                throw e;
            } catch (Exception e) {
                last = e;
                if (attempt < Cfg.MAX_RETRIES) backoff(attempt);
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        throw new ApiException("上传失败: " + (last == null ? "?" : last.getMessage()));
    }

    private long lastPublishAt = 0L;

    JSONObject publishForm(LinkedHashMap<String, String> form) throws Exception {
        stop.check();
        checkCooldown();
        if (lastPublishAt > 0) {
            long elapsed = System.currentTimeMillis() - lastPublishAt;
            long target = Cfg.PUB_MIN_DELAY + (long) (Math.random() * Math.max(0L, Cfg.PUB_MAX_DELAY - Cfg.PUB_MIN_DELAY));
            if (elapsed < target) {
                Util.sleep(target - elapsed);
                stop.check();
            }
        }
        if (!form.containsKey("channel")) {
            LinkedHashMap<String, String> full = new LinkedHashMap<>();
            full.put("channel", Cfg.CHANNEL);
            full.put("version", Cfg.VERSION);
            full.put("api_level", Cfg.API_LEVEL);
            full.put("phone_model", Crypto.unicodeLiteral(Cfg.PHONE_MODEL));
            full.put("os_info", Cfg.OS_INFO);
            full.put("device_name", Cfg.DEVICE_NAME);
            full.put("uid", uid);
            full.put("token", token);
            full.putAll(form);
            form = full;
        }
        // 发布 key 签名（8.0.66 UpControlPack/b.k）：
        // base4 + uid + token + sourcePath + varName + apkmd5
        String fuid = form.get("uid") == null ? uid : form.get("uid");
        String ftoken = form.get("token") == null ? token : form.get("token");
        String sourcePath = form.get("sourcePath") == null ? "" : form.get("sourcePath");
        String varName = form.get("varName") == null ? "" : form.get("varName");
        String apkmd5 = form.get("apkmd5") == null ? "" : form.get("apkmd5");
        form.put("key", Crypto.signKey(
                "channel=" + Cfg.CHANNEL,
                "version=" + Cfg.VERSION,
                "api_level=" + Cfg.API_LEVEL,
                "phone_model=" + Crypto.unicodeLiteral(Cfg.PHONE_MODEL),
                "uid=" + fuid,
                "token=" + ftoken,
                "sourcePath=" + sourcePath,
                "varName=" + varName,
                "apkmd5=" + apkmd5));
        byte[] body = encode(form).getBytes(StandardCharsets.UTF_8);
        // POST /up/save/add carries everything in the form body (8.0.66 UpGameActivity).
        JSONObject resp = exec("POST", Cfg.PUBLISH_BASE + "/up/save/add", new LinkedHashMap<String, String>(),
                body, "application/x-www-form-urlencoded");
        lastPublishAt = System.currentTimeMillis();
        return resp;
    }

    // ---------- transport ----------

    JSONObject get(String base, String path, LinkedHashMap<String, String> extra,
                   boolean withUid, boolean withToken, boolean pace,
                   String... signExtra) throws Exception {
        if (pace) {
            Util.pace(Cfg.MIN_DELAY, Cfg.MAX_DELAY);
            stop.check();
        }
        return exec("GET", base + path, query(withUid, withToken, extra, signExtra), null, null);
    }

    private LinkedHashMap<String, String> query(boolean withUid, boolean withToken,
                                                LinkedHashMap<String, String> extra,
                                                String... signExtra) {
        LinkedHashMap<String, String> q = new LinkedHashMap<>();
        q.put("channel", Cfg.CHANNEL);
        q.put("version", Cfg.VERSION);
        q.put("api_level", Cfg.API_LEVEL);
        q.put("phone_model", Crypto.unicodeLiteral(Cfg.PHONE_MODEL));
        q.put("os_info", Cfg.OS_INFO);
        if (withUid) q.put("uid", uid);
        if (withToken) q.put("token", token);
        if (extra != null) q.putAll(extra);
        java.util.ArrayList<String> items = new java.util.ArrayList<>();
        items.add("channel=" + Cfg.CHANNEL);
        items.add("version=" + Cfg.VERSION);
        items.add("api_level=" + Cfg.API_LEVEL);
        items.add("phone_model=" + Crypto.unicodeLiteral(Cfg.PHONE_MODEL));
        if (signExtra != null) items.addAll(java.util.Arrays.asList(signExtra));
        q.put("key", Crypto.signKey(items.toArray(new String[0])));
        return q;
    }

    private JSONObject exec(String method, String url, LinkedHashMap<String, String> query,
                            byte[] body, String contentType) throws Exception {
        Exception last = null;
        for (int attempt = 0; attempt <= Cfg.MAX_RETRIES; attempt++) {
            stop.check();
            checkCooldown();
            HttpURLConnection conn = null;
            try {
                String qs = encode(query);
                URL u = new URL(url + (qs.isEmpty() ? "" : "?" + qs));
                conn = open(u);
                conn.setRequestMethod(method);
                conn.setConnectTimeout(20000);
                conn.setReadTimeout(30000);
                conn.setRequestProperty("User-Agent", Cfg.UA);
                conn.setRequestProperty("Accept-Encoding", "gzip");
                conn.setRequestProperty("Connection", "Keep-Alive");
                if (body != null) {
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", contentType);
                    conn.setFixedLengthStreamingMode(body.length);
                    try (OutputStream out = conn.getOutputStream()) {
                        out.write(body);
                    }
                }
                conn.connect();
                int status = conn.getResponseCode();
                if (status == 429) {
                    setCooldown("HTTP 429");
                    throw new RateLimitException("HTTP 429");
                }
                if (status == 401 || status == 403) throw new AuthException("HTTP " + status);
                if (status >= 500) {
                    last = new IOException("HTTP " + status);
                    if (attempt < Cfg.MAX_RETRIES) { backoff(attempt); continue; }
                    break;
                }
                InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
                String text = readText(conn, in);
                if (status >= 400) throw new IOException("HTTP " + status + " " + head(text));
                JSONObject obj = new JSONObject(text);
                obj = decodeIfEnvelope(obj);
                checkPayload(obj);
                return obj;
            } catch (RateLimitException | AuthException e) {
                throw e;
            } catch (ApiException e) {
                throw e;
            } catch (Exception e) {
                last = e;
                if (attempt < Cfg.MAX_RETRIES) backoff(attempt);
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        throw new ApiException("请求失败: " + (last == null ? "?" : last.getMessage()));
    }

    private JSONObject uploadMultipart(String url, String field, String filename,
                                       byte[] data, String mime) throws Exception {
        Exception last = null;
        for (int attempt = 0; attempt <= Cfg.MAX_RETRIES; attempt++) {
            stop.check();
            checkCooldown();
            Util.pace(Cfg.UP_MIN_DELAY, Cfg.UP_MAX_DELAY);
            HttpURLConnection conn = null;
            try {
                String boundary = "----rtk" + Crypto.randomHex(8);
                ByteArrayOutputStream bos = new ByteArrayOutputStream(data.length + 512);
                String head = "--" + boundary + "\r\n" +
                        "Content-Disposition: form-data; name=\"" + field + "\"; filename=\"" + filename + "\"\r\n" +
                        "Content-Type: " + mime + "\r\n\r\n";
                bos.write(head.getBytes(StandardCharsets.UTF_8));
                bos.write(data);
                bos.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
                byte[] body = bos.toByteArray();

                conn = open(new URL(url));
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(30000);
                conn.setReadTimeout(60000);
                conn.setRequestProperty("User-Agent", Cfg.UA);
                conn.setRequestProperty("Accept-Encoding", "gzip");
                conn.setRequestProperty("Connection", "Keep-Alive");
                conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(body.length);
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(body);
                }
                int status = conn.getResponseCode();
                if (status == 429) {
                    setCooldown("上传 HTTP 429");
                    throw new RateLimitException("上传 HTTP 429");
                }
                if (status >= 400) throw new IOException("上传 HTTP " + status);
                String text = readText(conn, conn.getInputStream());
                return new JSONObject(text);
            } catch (RateLimitException e) {
                throw e;
            } catch (Exception e) {
                last = e;
                if (attempt < Cfg.MAX_RETRIES) backoff(attempt);
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        throw new ApiException("上传失败: " + (last == null ? "?" : last.getMessage()));
    }

    private static void saveTemp(File tmp, File dest) throws IOException {
        if (!tmp.isFile() || tmp.length() == 0) throw new IOException("保存文件失败：临时文件为空");
        if (dest.exists() && !dest.delete()) {
            // 继续尝试覆盖
        }
        if (!tmp.renameTo(dest)) {
            try (java.io.FileInputStream in = new java.io.FileInputStream(tmp);
                 FileOutputStream out = new FileOutputStream(dest)) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } catch (IOException e) {
                throw new IOException("保存文件失败：" + e.getMessage());
            }
            tmp.delete();
        }
        if (dest.length() == 0) throw new IOException("保存文件失败：写入为空");
    }

    private HttpURLConnection open(URL url) throws IOException {
        if (proxy != null && !proxy.isEmpty()) {
            String[] parts = proxy.split(":");
            if (parts.length == 2) {
                Proxy p = new Proxy(Proxy.Type.HTTP, new InetSocketAddress(parts[0], Integer.parseInt(parts[1])));
                return (HttpURLConnection) url.openConnection(p);
            }
        }
        return (HttpURLConnection) url.openConnection();
    }

    private JSONObject decodeIfEnvelope(JSONObject o) throws Exception {
        Object data = o.opt("data");
        if (data instanceof String && (o.has("iv") || o.has("validation"))) {
            String plain = Crypto.decryptEnvelope((String) data, o.optString("iv", ""));
            return new JSONObject(plain);
        }
        return o;
    }

    private void checkPayload(JSONObject o) throws Exception {
        if (o.has("validation") && !o.optBoolean("validation", true)) {
            throw new AuthException("validation=false：token 失效");
        }
        int code = o.optInt("code", 0);
        if (code == 429) {
            setCooldown("code=429");
            throw new RateLimitException("接口返回 code=429");
        }
        String msg = o.optString("msg", o.optString("message", ""));
        for (String kw : new String[]{"频繁", "验证码", "封禁", "冻结", "异常操作"}) {
            if (msg.contains(kw)) {
                setCooldown(msg);
                throw new RateLimitException("接口提示：" + msg);
            }
        }
    }

    private String readText(HttpURLConnection conn, InputStream in) throws IOException {
        if (in == null) return "";
        String encoding = conn.getContentEncoding();
        if (encoding != null && encoding.toLowerCase(Locale.US).contains("gzip")) {
            in = new GZIPInputStream(in);
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        try {
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > 16 * 1024 * 1024) break;
            }
        } finally {
            in.close();
        }
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    static byte[] readAll(File file) throws IOException {
        long len = file.length();
        if (len > Integer.MAX_VALUE - 64) throw new IOException("文件过大");
        ByteArrayOutputStream bos = new ByteArrayOutputStream((int) len);
        try (InputStream in = new java.io.FileInputStream(file)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    static String encode(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            try {
                sb.append(URLEncoder.encode(e.getKey(), "UTF-8"));
                sb.append('=');
                sb.append(URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), "UTF-8"));
            } catch (Exception ignored) {}
        }
        return sb.toString();
    }

    static String head(String text) {
        return text.length() > 200 ? text.substring(0, 200) : text;
    }

    private void backoff(int attempt) {
        long ms = Math.min(60000, 1500L * (1L << attempt)) + (long) (Math.random() * 1000);
        Util.sleep(ms);
    }

    private void setCooldown(String reason) {
        cooldownUntil = System.currentTimeMillis() / 1000L + Cfg.COOLDOWN_SECONDS;
        db.kvSet("cooldown_until", String.valueOf(cooldownUntil));
        db.kvSet("cooldown_reason", reason.length() > 200 ? reason.substring(0, 200) : reason);
        Logger.log("触发限流/风控：" + head(reason) + "，冷却 " + Cfg.COOLDOWN_SECONDS + " 秒");
    }

    private void checkCooldown() throws RateLimitException {
        if (cooldownUntil < 0) {
            String raw = db.kvGet("cooldown_until");
            try {
                cooldownUntil = raw == null ? 0 : Long.parseLong(raw);
            } catch (NumberFormatException e) {
                cooldownUntil = 0;
            }
        }
        long now = System.currentTimeMillis() / 1000L;
        if (cooldownUntil > now) {
            String reason = db.kvGet("cooldown_reason");
            String until = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(cooldownUntil * 1000L));
            throw new RateLimitException("冷却中，到 " + until + " 再跑（" + (reason == null ? "" : head(reason)) + "）");
        }
    }
}
