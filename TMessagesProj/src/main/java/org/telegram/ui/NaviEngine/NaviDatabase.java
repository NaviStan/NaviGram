package org.telegram.ui.NaviEngine;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.Environment;

import org.telegram.messenger.ApplicationLoader;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

public final class NaviDatabase extends SQLiteOpenHelper {

    public static final String DB_NAME = "navi_engine.db";
    private static final int DB_VERSION = 1;
    public static final long OSINT_CACHE_TTL_MS = 24L * 60L * 60L * 1000L;

    private static volatile NaviDatabase instance;

    public static final class OsintCacheEntry {
        public final String target;
        public final String resultJson;
        public final long ts;

        public OsintCacheEntry(String target, String resultJson, long ts) {
            this.target = target;
            this.resultJson = resultJson;
            this.ts = ts;
        }

        public boolean isFresh() {
            return (System.currentTimeMillis() - ts) <= OSINT_CACHE_TTL_MS;
        }
    }

    private NaviDatabase(Context context) {
        super(context.getApplicationContext(), DB_NAME, null, DB_VERSION);
    }

    public static NaviDatabase getInstance() {
        if (instance == null) {
            synchronized (NaviDatabase.class) {
                if (instance == null) {
                    instance = new NaviDatabase(ApplicationLoader.applicationContext);
                }
            }
        }
        return instance;
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        try {
            db.enableWriteAheadLogging();
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onOpen(SQLiteDatabase db) {
        super.onOpen(db);
        try {
            Cursor c = db.rawQuery("PRAGMA journal_mode=WAL;", null);
            if (c != null) {
                c.close();
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        try {
            Cursor c = db.rawQuery("PRAGMA auto_vacuum = INCREMENTAL;", null);
            if (c != null) c.close();
        } catch (Exception ignored) {
        }

        db.execSQL("CREATE TABLE IF NOT EXISTS profile_history(" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "user_id INTEGER, " +
                "field TEXT, " +
                "old_value TEXT, " +
                "new_value TEXT, " +
                "ts INTEGER)");
        db.execSQL("CREATE TABLE IF NOT EXISTS deleted_log(" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "chat_id INTEGER, " +
                "msg_id INTEGER, " +
                "sender_id INTEGER, " +
                "text TEXT, " +
                "media_path TEXT, " +
                "ts INTEGER)");
        db.execSQL("CREATE TABLE IF NOT EXISTS message_history(" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "chat_id INTEGER, " +
                "msg_id INTEGER, " +
                "sender_id INTEGER, " +
                "text TEXT, " +
                "old_text TEXT, " +
                "media_path TEXT, " +
                "is_deleted INTEGER DEFAULT 0, " +
                "ts INTEGER)");
        db.execSQL("CREATE TABLE IF NOT EXISTS watchlist(" +
                "target_id INTEGER PRIMARY KEY, " +
                "username TEXT, " +
                "note TEXT, " +
                "active INTEGER, " +
                "ts INTEGER)");
        db.execSQL("CREATE TABLE IF NOT EXISTS osint_cache(" +
                "target TEXT PRIMARY KEY, " +
                "result_json TEXT, " +
                "ts INTEGER)");

        if (org.telegram.messenger.BuildConfig.ENABLE_FTS5) {
            try {
                db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS messages_fts " +
                        "USING fts5(text, old_text, content='message_history', content_rowid='id')");
                db.execSQL("CREATE TRIGGER IF NOT EXISTS message_history_ai AFTER INSERT ON message_history BEGIN " +
                        "INSERT INTO messages_fts(rowid, text, old_text) VALUES (new.id, new.text, new.old_text); END;");
                db.execSQL("CREATE TRIGGER IF NOT EXISTS message_history_ad AFTER DELETE ON message_history BEGIN " +
                        "INSERT INTO messages_fts(messages_fts, rowid, text, old_text) VALUES ('delete', old.id, old.text, old.old_text); END;");
                db.execSQL("CREATE TRIGGER IF NOT EXISTS message_history_au AFTER UPDATE ON message_history BEGIN " +
                        "INSERT INTO messages_fts(messages_fts, rowid, text, old_text) VALUES ('delete', old.id, old.text, old.old_text); " +
                        "INSERT INTO messages_fts(rowid, text, old_text) VALUES (new.id, new.text, new.old_text); END;");
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        onCreate(db);
    }

    public synchronized void insertProfileHistory(long userId, String field, String oldValue, String newValue) {
        if (oldValue != null && oldValue.equals(newValue)) {
            return;
        }
        try {
            ContentValues cv = new ContentValues();
            cv.put("user_id", userId);
            cv.put("field", field == null ? "" : field);
            cv.put("old_value", oldValue == null ? "" : oldValue);
            cv.put("new_value", newValue == null ? "" : newValue);
            cv.put("ts", System.currentTimeMillis());
            getWritableDatabase().insert("profile_history", null, cv);
        } catch (Exception ignored) {
        }
    }

    public synchronized List<String> getProfileHistory(long userId, int limit) {
        List<String> list = new ArrayList<>();
        Cursor c = null;
        try {
            c = getReadableDatabase().rawQuery(
                    "SELECT field, old_value, new_value, ts FROM profile_history WHERE user_id = ? ORDER BY ts DESC LIMIT ?",
                    new String[]{String.valueOf(userId), String.valueOf(limit)});
            while (c.moveToNext()) {
                list.add(c.getString(0) + ": " + c.getString(1) + " → " + c.getString(2));
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return list;
    }

    public synchronized void insertDeletedLog(long chatId, int msgId, long senderId, String text, String mediaPath) {
        try {
            ContentValues cv = new ContentValues();
            cv.put("chat_id", chatId);
            cv.put("msg_id", msgId);
            cv.put("sender_id", senderId);
            cv.put("text", text == null ? "" : text);
            cv.put("media_path", mediaPath == null ? "" : mediaPath);
            cv.put("ts", System.currentTimeMillis());
            getWritableDatabase().insert("deleted_log", null, cv);
        } catch (Exception ignored) {
        }
    }

    public synchronized boolean isInWatchlist(long targetId) {
        Cursor c = null;
        try {
            c = getReadableDatabase().rawQuery(
                    "SELECT active FROM watchlist WHERE target_id = ? LIMIT 1",
                    new String[]{String.valueOf(targetId)});
            if (c.moveToFirst()) {
                return c.getInt(0) == 1;
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return false;
    }

    public synchronized boolean toggleWatchlist(long targetId, String username, String note) {
        boolean currentlyActive = isInWatchlist(targetId);
        try {
            if (currentlyActive) {
                getWritableDatabase().delete("watchlist", "target_id = ?", new String[]{String.valueOf(targetId)});
                return false;
            } else {
                ContentValues cv = new ContentValues();
                cv.put("target_id", targetId);
                cv.put("username", username == null ? "" : username);
                cv.put("note", note == null ? "" : note);
                cv.put("active", 1);
                cv.put("ts", System.currentTimeMillis());
                getWritableDatabase().insertWithOnConflict("watchlist", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
                return true;
            }
        } catch (Exception e) {
            return currentlyActive;
        }
    }

    public synchronized void putOsintCache(String target, String resultJson) {
        if (target == null || target.trim().isEmpty() || resultJson == null) {
            return;
        }
        try {
            ContentValues cv = new ContentValues();
            cv.put("target", target.trim().toLowerCase());
            cv.put("result_json", resultJson);
            cv.put("ts", System.currentTimeMillis());
            getWritableDatabase().insertWithOnConflict("osint_cache", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception ignored) {
        }
    }

    public synchronized OsintCacheEntry getOsintCache(String target) {
        if (target == null || target.trim().isEmpty()) {
            return null;
        }
        Cursor c = null;
        try {
            String key = target.trim().toLowerCase();
            c = getReadableDatabase().rawQuery(
                    "SELECT target, result_json, ts FROM osint_cache WHERE target = ? LIMIT 1",
                    new String[]{key});
            if (c.moveToFirst()) {
                return new OsintCacheEntry(c.getString(0), c.getString(1), c.getLong(2));
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return null;
    }

    public synchronized void clearOsintCache() {
        try {
            getWritableDatabase().delete("osint_cache", null, null);
        } catch (Exception ignored) {
        }
    }

    public synchronized void clearAll() {
        SQLiteDatabase db = null;
        try {
            db = getWritableDatabase();
            db.beginTransaction();
            db.delete("profile_history", null, null);
            db.delete("deleted_log", null, null);
            db.delete("watchlist", null, null);
            db.delete("osint_cache", null, null);
            db.setTransactionSuccessful();
        } catch (Exception ignored) {
        } finally {
            if (db != null && db.inTransaction()) {
                try {
                    db.endTransaction();
                } catch (Exception ignored) {
                }
            }
        }
    }

    public synchronized int countRows(String tableName) {
        if (!"profile_history".equals(tableName)
                && !"deleted_log".equals(tableName)
                && !"watchlist".equals(tableName)
                && !"osint_cache".equals(tableName)) {
            return 0;
        }
        Cursor c = null;
        try {
            c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM " + tableName, null);
            if (c.moveToFirst()) {
                return c.getInt(0);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return 0;
    }

    public synchronized String exportDatabaseFile() {
        Context ctx = ApplicationLoader.applicationContext;
        File src = ctx.getDatabasePath(DB_NAME);
        if (src == null || !src.exists()) {
            getReadableDatabase();
            src = ctx.getDatabasePath(DB_NAME);
        }
        if (src == null || !src.exists()) {
            return null;
        }

        try {
            Cursor c = getWritableDatabase().rawQuery("PRAGMA wal_checkpoint(FULL);", null);
            if (c != null) c.close();
        } catch (Exception ignored) {
        }

        File outDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        if (outDir == null || (!outDir.exists() && !outDir.mkdirs()) || !outDir.canWrite()) {
            outDir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS);
        }
        if (outDir == null) {
            outDir = ctx.getCacheDir();
        }
        if (!outDir.exists()) {
            outDir.mkdirs();
        }

        File dst = new File(outDir, "navi_engine_backup_" + System.currentTimeMillis() + ".db");
        FileInputStream fis = null;
        FileOutputStream fos = null;
        try {
            fis = new FileInputStream(src);
            fos = new FileOutputStream(dst);
            byte[] buf = new byte[8192];
            int len;
            while ((len = fis.read(buf)) > 0) {
                fos.write(buf, 0, len);
            }
            fos.flush();
            return dst.getAbsolutePath();
        } catch (Exception e) {
            return null;
        } finally {
            if (fis != null) {
                try {
                    fis.close();
                } catch (Exception ignored) {
                }
            }
            if (fos != null) {
                try {
                    fos.close();
                } catch (Exception ignored) {
                }
            }
        }
    }
}
