package com.rtk.crawler;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

class Db extends SQLiteOpenHelper {
    static final String DB_NAME = "rtk.db";
    static final int DB_VERSION = 2;

    static class Media {
        long id;
        long workId;
        String kind;
        String url;
        String path;
        String sha;
        String phash;
        String status;
        String uploadedUrl;
    }

    private static final SimpleDateFormat TS = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
    private static final SimpleDateFormat DAY = new SimpleDateFormat("yyyy-MM-dd", Locale.US);

    Db(Context context) {
        super(context.getApplicationContext(), DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS works(" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "source_key TEXT UNIQUE NOT NULL," +
                "work_id TEXT, uid TEXT, author TEXT," +
                "title TEXT, text TEXT," +
                "images_json TEXT DEFAULT '[]'," +
                "files_json TEXT DEFAULT '[]'," +
                "meta_json TEXT DEFAULT '{}'," +
                "apk_path TEXT, apk_upload_json TEXT," +
                "detail_fetched INTEGER DEFAULT 0," +
                "status TEXT NOT NULL DEFAULT 'new'," +
                "publish_id TEXT, note TEXT, updated_at TEXT)");
        db.execSQL("CREATE TABLE IF NOT EXISTS media(" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "work_id INTEGER NOT NULL," +
                "kind TEXT NOT NULL DEFAULT 'image'," +
                "url TEXT, path TEXT, sha256 TEXT, phash TEXT," +
                "status TEXT NOT NULL DEFAULT 'downloaded'," +
                "uploaded_url TEXT)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_sha ON media(sha256)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_work ON media(work_id)");
        db.execSQL("CREATE TABLE IF NOT EXISTS kv(k TEXT PRIMARY KEY, v TEXT)");
        db.execSQL("CREATE TABLE IF NOT EXISTS quota(day TEXT NOT NULL, kind TEXT NOT NULL, n INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(day, kind))");
        db.execSQL("CREATE TABLE IF NOT EXISTS ledger(kind TEXT NOT NULL, value TEXT NOT NULL, work_key TEXT, created_at TEXT, PRIMARY KEY(kind, value))");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        onCreate(db);
    }

    private static String now() {
        return TS.format(new Date());
    }

    static String today() {
        return DAY.format(new Date());
    }

    // ---------- works ----------

    long upsertWork(String sourceKey, String workId, String uid, String author,
                    String title, String text, JSONArray images, JSONArray files, JSONObject meta) {
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT id FROM works WHERE source_key=?", new String[]{sourceKey});
        long id = -1;
        try {
            if (c.moveToFirst()) id = c.getLong(0);
        } finally {
            c.close();
        }
        if (id > 0) return id;
        ContentValues v = new ContentValues();
        v.put("source_key", sourceKey);
        v.put("work_id", workId);
        v.put("uid", uid);
        v.put("author", author);
        v.put("title", title);
        v.put("text", text);
        v.put("images_json", images == null ? "[]" : images.toString());
        v.put("files_json", files == null ? "[]" : files.toString());
        v.put("meta_json", meta == null ? "{}" : meta.toString());
        v.put("status", "new");
        v.put("updated_at", now());
        return getWritableDatabase().insert("works", null, v);
    }

    JSONObject getWork(long id) {
        Cursor c = getReadableDatabase().rawQuery("SELECT * FROM works WHERE id=?", new String[]{String.valueOf(id)});
        try {
            if (!c.moveToFirst()) return null;
            JSONObject o = new JSONObject();
            for (int i = 0; i < c.getColumnCount(); i++) {
                String name = c.getColumnName(i);
                switch (c.getType(i)) {
                    case Cursor.FIELD_TYPE_INTEGER:
                        o.put(name, c.getLong(i));
                        break;
                    case Cursor.FIELD_TYPE_NULL:
                        o.put(name, JSONObject.NULL);
                        break;
                    default:
                        o.put(name, c.getString(i) == null ? "" : c.getString(i));
                }
            }
            return o;
        } catch (Exception e) {
            return null;
        } finally {
            c.close();
        }
    }

    void setDetail(long id, String title, String text, JSONArray images,
                   JSONArray files, JSONObject meta) {
        ContentValues v = new ContentValues();
        v.put("title", title);
        v.put("text", text);
        v.put("images_json", images == null ? "[]" : images.toString());
        v.put("files_json", files == null ? "[]" : files.toString());
        v.put("meta_json", meta == null ? "{}" : meta.toString());
        v.put("detail_fetched", 1);
        v.put("updated_at", now());
        getWritableDatabase().update("works", v, "id=?", new String[]{String.valueOf(id)});
    }

    void setApk(long id, String path) {
        ContentValues v = new ContentValues();
        v.put("apk_path", path);
        v.put("updated_at", now());
        getWritableDatabase().update("works", v, "id=?", new String[]{String.valueOf(id)});
    }

    void setApkUpload(long id, JSONObject info) {
        ContentValues v = new ContentValues();
        v.put("apk_upload_json", info == null ? "" : info.toString());
        v.put("updated_at", now());
        getWritableDatabase().update("works", v, "id=?", new String[]{String.valueOf(id)});
    }

    void setStatus(long id, String status, String note, String publishId) {
        ContentValues v = new ContentValues();
        v.put("status", status);
        if (note != null) v.put("note", note);
        if (publishId != null) v.put("publish_id", publishId);
        v.put("updated_at", now());
        getWritableDatabase().update("works", v, "id=?", new String[]{String.valueOf(id)});
    }

    // ---------- media ----------

    long addMedia(long workId, String kind, String url, String path,
                  String sha, String phash, String status) {
        ContentValues v = new ContentValues();
        v.put("work_id", workId);
        v.put("kind", kind);
        v.put("url", url);
        v.put("path", path);
        v.put("sha256", sha);
        v.put("phash", phash);
        v.put("status", status);
        return getWritableDatabase().insert("media", null, v);
    }

    List<Media> mediaByWork(long workId) {
        List<Media> list = new ArrayList<>();
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT * FROM media WHERE work_id=? AND status!='deleted' ORDER BY id",
                new String[]{String.valueOf(workId)});
        try {
            while (c.moveToNext()) {
                Media m = new Media();
                m.id = c.getLong(c.getColumnIndexOrThrow("id"));
                m.workId = c.getLong(c.getColumnIndexOrThrow("work_id"));
                m.kind = safe(c.getString(c.getColumnIndexOrThrow("kind")));
                m.url = safe(c.getString(c.getColumnIndexOrThrow("url")));
                m.path = safe(c.getString(c.getColumnIndexOrThrow("path")));
                m.sha = safe(c.getString(c.getColumnIndexOrThrow("sha256")));
                m.phash = safe(c.getString(c.getColumnIndexOrThrow("phash")));
                m.status = safe(c.getString(c.getColumnIndexOrThrow("status")));
                m.uploadedUrl = safe(c.getString(c.getColumnIndexOrThrow("uploaded_url")));
                list.add(m);
            }
        } finally {
            c.close();
        }
        return list;
    }

    /** 仅在与已发布(published)的其他作品对比时视为重复，避免失败/未发布缓存误拦。 */
    boolean hasPublishedSha(String sha, String kind, long excludeWorkId) {
        if (sha == null || sha.isEmpty()) return false;
        Cursor c;
        if (kind == null) {
            c = getReadableDatabase().rawQuery(
                    "SELECT 1 FROM media m JOIN works w ON w.id=m.work_id " +
                    "WHERE m.sha256=? AND m.status!='deleted' AND w.status='published' AND m.work_id!=? LIMIT 1",
                    new String[]{sha, String.valueOf(excludeWorkId)});
        } else {
            c = getReadableDatabase().rawQuery(
                    "SELECT 1 FROM media m JOIN works w ON w.id=m.work_id " +
                    "WHERE m.sha256=? AND m.kind=? AND m.status!='deleted' AND w.status='published' AND m.work_id!=? LIMIT 1",
                    new String[]{sha, kind, String.valueOf(excludeWorkId)});
        }
        try {
            return c.moveToFirst();
        } finally {
            c.close();
        }
    }

    List<String> publishedPhashes(long excludeWorkId) {
        List<String> list = new ArrayList<>();
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT m.phash FROM media m JOIN works w ON w.id=m.work_id " +
                "WHERE m.kind='image' AND m.phash IS NOT NULL AND m.status!='deleted' " +
                "AND w.status='published' AND m.work_id!=?",
                new String[]{String.valueOf(excludeWorkId)});
        try {
            while (c.moveToNext()) {
                String p = c.getString(0);
                if (p != null && !p.isEmpty()) list.add(p);
            }
        } finally {
            c.close();
        }
        return list;
    }

    boolean hasSha(String sha, String kind) {
        if (sha == null || sha.isEmpty()) return false;
        Cursor c;
        if (kind == null) {
            c = getReadableDatabase().rawQuery(
                    "SELECT 1 FROM media WHERE sha256=? AND status!='deleted' LIMIT 1", new String[]{sha});
        } else {
            c = getReadableDatabase().rawQuery(
                    "SELECT 1 FROM media WHERE sha256=? AND kind=? AND status!='deleted' LIMIT 1",
                    new String[]{sha, kind});
        }
        try {
            return c.moveToFirst();
        } finally {
            c.close();
        }
    }

    List<String> allPhashes() {
        List<String> list = new ArrayList<>();
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT phash FROM media WHERE kind='image' AND phash IS NOT NULL AND status!='deleted'", null);
        try {
            while (c.moveToNext()) {
                String p = c.getString(0);
                if (p != null && !p.isEmpty()) list.add(p);
            }
        } finally {
            c.close();
        }
        return list;
    }

    void markWorkMediaDeleted(long workId) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues mv = new ContentValues();
        mv.put("status", "deleted");
        mv.put("path", "");
        db.update("media", mv, "work_id=?", new String[]{String.valueOf(workId)});

        ContentValues wv = new ContentValues();
        wv.put("apk_path", "");
        wv.put("updated_at", now());
        db.update("works", wv, "id=?", new String[]{String.valueOf(workId)});
    }

    void setMediaUploaded(long id, String uploadedUrl) {
        ContentValues v = new ContentValues();
        v.put("status", "uploaded");
        v.put("uploaded_url", uploadedUrl);
        getWritableDatabase().update("media", v, "id=?", new String[]{String.valueOf(id)});
    }

    // ---------- ledger (搬运过的指纹) ----------

    boolean ledgerHas(String kind, String value) {
        if (value == null || value.isEmpty()) return false;
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT 1 FROM ledger WHERE kind=? AND value=? LIMIT 1", new String[]{kind, value});
        try {
            return c.moveToFirst();
        } finally {
            c.close();
        }
    }

    void ledgerAdd(String kind, String value, String workKey) {
        if (value == null || value.isEmpty()) return;
        ContentValues v = new ContentValues();
        v.put("kind", kind);
        v.put("value", value);
        v.put("work_key", workKey);
        v.put("created_at", now());
        getWritableDatabase().insertWithOnConflict("ledger", null, v, SQLiteDatabase.CONFLICT_IGNORE);
    }

    // ---------- kv ----------

    String kvGet(String key) {
        Cursor c = getReadableDatabase().rawQuery("SELECT v FROM kv WHERE k=?", new String[]{key});
        try {
            return c.moveToFirst() ? c.getString(0) : null;
        } finally {
            c.close();
        }
    }

    void kvSet(String key, String value) {
        ContentValues v = new ContentValues();
        v.put("k", key);
        v.put("v", value);
        getWritableDatabase().insertWithOnConflict("kv", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    // ---------- quota ----------

    int quotaGet(String kind) {
        Cursor c = getReadableDatabase().rawQuery("SELECT n FROM quota WHERE day=? AND kind=?",
                new String[]{today(), kind});
        try {
            return c.moveToFirst() ? c.getInt(0) : 0;
        } finally {
            c.close();
        }
    }

    synchronized int quotaInc(String kind) {
        SQLiteDatabase db = getWritableDatabase();
        String day = today();
        db.beginTransaction();
        try {
            int next = 1;
            Cursor c = db.rawQuery("SELECT n FROM quota WHERE day=? AND kind=?",
                    new String[]{day, kind});
            try {
                if (c.moveToFirst()) next = c.getInt(0) + 1;
            } finally {
                c.close();
            }
            ContentValues v = new ContentValues();
            v.put("n", next);
            int rows = db.update("quota", v, "day=? AND kind=?", new String[]{day, kind});
            if (rows == 0) {
                v.put("day", day);
                v.put("kind", kind);
                db.insert("quota", null, v);
            }
            db.setTransactionSuccessful();
            return next;
        } finally {
            db.endTransaction();
        }
    }

    int countByStatus(String status) {
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM works WHERE status=?", new String[]{status});
        try {
            return c.moveToFirst() ? c.getInt(0) : 0;
        } finally {
            c.close();
        }
    }

    int resetDuplicateAndFailed() {
        ContentValues v = new ContentValues();
        v.put("status", "new");
        v.put("note", "");
        v.put("updated_at", now());
        return getWritableDatabase().update("works", v,
                "status IN ('duplicate','failed')", null);
    }

    void clearAllCachedMediaRecords() {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues mv = new ContentValues();
        mv.put("status", "deleted");
        mv.put("path", "");
        db.update("media", mv, "status!='deleted'", null);

        ContentValues wv = new ContentValues();
        wv.put("apk_path", "");
        wv.put("updated_at", now());
        db.update("works", wv, null, null);
    }

    String stats() {
        StringBuilder sb = new StringBuilder();
        sb.append("发布 ").append(quotaGet("publish")).append("/").append(Cfg.MAX_PUBLISH_PER_DAY);
        sb.append("，下载 ").append(quotaGet("download")).append("/").append(Cfg.MAX_DOWNLOAD_PER_DAY);
        sb.append("，上传 ").append(quotaGet("upload"));
        return sb.toString();
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
