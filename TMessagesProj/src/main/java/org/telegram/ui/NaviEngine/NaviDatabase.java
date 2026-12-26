package org.telegram.ui.NaviEngine;

import android.content.Context;
import android.os.Environment;

import org.telegram.messenger.ApplicationLoader;

import java.io.File;
import java.util.List;

/**
 * Legacy compatibility facade delegating strictly to the single {@link navigram.storage.NaviDatabase}
 * instance so only one SQLiteOpenHelper opens {@code navi_engine.db}.
 */
public final class NaviDatabase {

    public static final String DB_NAME = navigram.storage.NaviDatabase.DB_NAME;
    public static final long OSINT_CACHE_TTL_MS = navigram.storage.NaviDatabase.OSINT_CACHE_TTL_MS;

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

    private NaviDatabase() {
    }

    public static NaviDatabase getInstance() {
        if (instance == null) {
            synchronized (NaviDatabase.class) {
                if (instance == null) {
                    instance = new NaviDatabase();
                }
            }
        }
        return instance;
    }

    private navigram.storage.NaviDatabase core() {
        return navigram.storage.NaviDatabase.getInstance(ApplicationLoader.applicationContext);
    }

    public void insertProfileHistory(long userId, String field, String oldValue, String newValue) {
        core().insertProfileHistory(userId, field, oldValue, newValue);
    }

    public List<String> getProfileHistory(long userId, int limit) {
        return core().getProfileHistory(userId, limit);
    }

    public void insertDeletedLog(long chatId, int msgId, long senderId, String text, String mediaPath) {
        core().insertDeletedLog(chatId, msgId, senderId, text, mediaPath);
    }

    public boolean isInWatchlist(long targetId) {
        return core().isInWatchlist(targetId);
    }

    public boolean toggleWatchlist(long targetId, String username, String note) {
        return core().toggleWatchlist(targetId, username, note);
    }

    public void putOsintCache(String target, String resultJson) {
        core().putOsintCache(target, resultJson);
    }

    public OsintCacheEntry getOsintCache(String target) {
        navigram.storage.NaviDatabase.OsintCacheEntry e = core().getOsintCache(target);
        return e == null ? null : new OsintCacheEntry(e.target, e.resultJson, e.ts);
    }

    public void clearOsintCache() {
        core().clearOsintCache();
    }

    public void clearAll() {
        core().clearAll();
    }

    public int countRows(String tableName) {
        return core().countRows(tableName);
    }

    public String exportDatabaseFile() {
        Context ctx = ApplicationLoader.applicationContext;
        File outDir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS);
        if (outDir == null) {
            outDir = ctx.getCacheDir();
        }
        if (!outDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            outDir.mkdirs();
        }
        File dst = new File(outDir, "navi_engine_backup_" + System.currentTimeMillis() + ".db");
        return core().vacuumInto(dst) ? dst.getAbsolutePath() : null;
    }
}
