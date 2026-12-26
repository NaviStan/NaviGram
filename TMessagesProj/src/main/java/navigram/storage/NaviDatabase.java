package navigram.storage;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Unified singleton access to {@code navi_engine.db} (SQLite WAL, synchronous=NORMAL,
 * busy_timeout=5000, FTS5 with automatic LIKE fallback if OEM SQLite lacks FTS5).
 */
public final class NaviDatabase {

    public static final String DB_NAME = "navi_engine.db";
    public static final int DB_VERSION = 6;
    public static final long OSINT_CACHE_TTL_MS = 24L * 60L * 60L * 1000L;
    public static final long OSINT_CACHE_RETENTION_MS = 7L * 24L * 60L * 60L * 1000L;
    public static final long EVENTS_RETENTION_MS = 30L * 24L * 60L * 60L * 1000L;
    public static final int PENDING_SYNC_LIMIT = 1000;
    public static final int EDIT_HISTORY_MAX_VERSIONS = 10;
    public static final int EDIT_HISTORY_MAX_CHARS = 4096;

    private static final int MAX_FTS_TOKENS = 12;
    private static final Pattern FTS_TOKEN_PATTERN = Pattern.compile("[\\p{L}\\p{N}_]+");
    private static final Set<String> FTS_STOP_OPS = new HashSet<>(Arrays.asList("and", "or", "not", "near"));

    private static final Set<String> ALLOWED_COUNT_TABLES = new HashSet<>(Arrays.asList(
            "profile_history",
            "deleted_log",
            "watchlist",
            "osint_cache",
            "pending_sync",
            "unified_events",
            "message_edit_history"
    ));

    private static volatile NaviDatabase instance;

    private final SqlBackend backend;
    private boolean fts5Available;

    public interface SqlBackend {
        void execSql(String sql, Object[] args);
        List<String[]> query(String sql, String[] args);
        void beginTransaction();
        void setTransactionSuccessful();
        void endTransaction();
        File getDatabaseFile();
        void close();
        void reopen();
        boolean vacuumInto(File dst);
    }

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

    public static final class PendingSyncRecord {
        public final long id;
        public final String endpoint;
        public final String payloadJson;
        public final String contentHash;
        public final int attempts;
        public final long createdAt;

        public PendingSyncRecord(long id, String endpoint, String payloadJson, String contentHash, int attempts, long createdAt) {
            this.id = id;
            this.endpoint = endpoint;
            this.payloadJson = payloadJson;
            this.contentHash = contentHash;
            this.attempts = attempts;
            this.createdAt = createdAt;
        }
    }

    public static final class UnifiedEventRecord {
        public final long id;
        public final String source;
        public final String externalId;
        public final String author;
        public final String title;
        public final String text;
        public final String url;
        public final String contentHash;
        public final long timestamp;

        public UnifiedEventRecord(long id, String source, String externalId, String author, String title,
                                  String text, String url, String contentHash, long timestamp) {
            this.id = id;
            this.source = source;
            this.externalId = externalId;
            this.author = author;
            this.title = title;
            this.text = text;
            this.url = url;
            this.contentHash = contentHash;
            this.timestamp = timestamp;
        }
    }

    public static final class EditVersionRecord {
        public final long dialogId;
        public final int msgId;
        public final int version;
        public final String text;
        public final long editedAt;

        public EditVersionRecord(long dialogId, int msgId, int version, String text, long editedAt) {
            this.dialogId = dialogId;
            this.msgId = msgId;
            this.version = version;
            this.text = text;
            this.editedAt = editedAt;
        }
    }

    public static final class WatchlistEntry {
        public final long targetId;
        public final String username;
        public final String note;
        public final int active;
        public final long ts;

        public WatchlistEntry(long targetId, String username, String note, int active, long ts) {
            this.targetId = targetId;
            this.username = username;
            this.note = note;
            this.active = active;
            this.ts = ts;
        }
    }

    private static final class AndroidSqlBackend extends SQLiteOpenHelper implements SqlBackend {
        private final Context appContext;
        private final String dbName;

        AndroidSqlBackend(Context context, String dbName) {
            super(context.getApplicationContext(), dbName, null, DB_VERSION);
            this.appContext = context.getApplicationContext();
            this.dbName = dbName;
        }

        @Override
        public void onConfigure(SQLiteDatabase db) {
            super.onConfigure(db);
            // WAL is enabled through the framework API (not "PRAGMA journal_mode=WAL").
            try {
                db.enableWriteAheadLogging();
            } catch (Exception ignored) {
            }
            applyPragmas(db);
        }

        @Override
        public void onOpen(SQLiteDatabase db) {
            super.onOpen(db);
            applyPragmas(db);
        }

        private void applyPragmas(SQLiteDatabase db) {
            String[] pragmas = {
                    "PRAGMA synchronous=NORMAL;",
                    "PRAGMA busy_timeout=5000;"
            };
            for (String p : pragmas) {
                try {
                    runQueryStatement(db, p, null);
                } catch (Exception ignored) {
                }
            }
        }

        /** PRAGMA/SELECT return rows on Android and must go through rawQuery, not execSQL. */
        private static boolean isQueryStatement(String sql) {
            if (sql == null) return false;
            String head = sql.trim().toUpperCase(Locale.ROOT);
            return head.startsWith("PRAGMA") || head.startsWith("SELECT");
        }

        private static void runQueryStatement(SQLiteDatabase db, String sql, Object[] args) {
            String[] strArgs = null;
            if (args != null && args.length > 0) {
                strArgs = new String[args.length];
                for (int i = 0; i < args.length; i++) {
                    strArgs[i] = args[i] == null ? null : String.valueOf(args[i]);
                }
            }
            try (Cursor c = db.rawQuery(sql, strArgs)) {
                if (c != null) c.moveToFirst();
            }
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            // Schema initialization is driven by NaviDatabase.initSchema()
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            // Additive schema migration is driven by NaviDatabase.initSchema()
        }

        @Override
        public void execSql(String sql, Object[] args) {
            SQLiteDatabase db = getWritableDatabase();
            if (isQueryStatement(sql)) {
                if (sql.trim().toUpperCase(Locale.ROOT).startsWith("PRAGMA JOURNAL_MODE")) {
                    // WAL is already configured via enableWriteAheadLogging() in onConfigure().
                    return;
                }
                runQueryStatement(db, sql, args);
            } else if (args == null || args.length == 0) {
                db.execSQL(sql);
            } else {
                db.execSQL(sql, args);
            }
        }

        @Override
        public List<String[]> query(String sql, String[] args) {
            List<String[]> rows = new ArrayList<>();
            Cursor c = null;
            try {
                c = getReadableDatabase().rawQuery(sql, args);
                if (c != null) {
                    int cols = c.getColumnCount();
                    while (c.moveToNext()) {
                        String[] row = new String[cols];
                        for (int i = 0; i < cols; i++) {
                            row[i] = c.isNull(i) ? "" : c.getString(i);
                        }
                        rows.add(row);
                    }
                }
            } finally {
                if (c != null) {
                    c.close();
                }
            }
            return rows;
        }

        @Override
        public void beginTransaction() {
            getWritableDatabase().beginTransaction();
        }

        @Override
        public void setTransactionSuccessful() {
            getWritableDatabase().setTransactionSuccessful();
        }

        @Override
        public void endTransaction() {
            SQLiteDatabase db = getWritableDatabase();
            if (db.inTransaction()) {
                db.endTransaction();
            }
        }

        @Override
        public File getDatabaseFile() {
            File f = appContext.getDatabasePath(dbName);
            if (f == null || !f.exists()) {
                getReadableDatabase();
                f = appContext.getDatabasePath(dbName);
            }
            return f;
        }

        @Override
        public void reopen() {
            getWritableDatabase();
        }

        @Override
        public boolean vacuumInto(File dst) {
            if (dst == null) return false;
            if (dst.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dst.delete();
            }
            try {
                Cursor c = getWritableDatabase().rawQuery("PRAGMA wal_checkpoint(FULL);", null);
                if (c != null) c.close();
            } catch (Exception ignored) {
            }
            try {
                String escaped = dst.getAbsolutePath().replace("'", "''");
                getWritableDatabase().execSQL("VACUUM INTO '" + escaped + "'");
                return dst.exists() && dst.length() > 0;
            } catch (Exception e) {
                // Fallback for older SQLite < 3.27
                File src = getDatabaseFile();
                if (src == null || !src.exists()) {
                    return false;
                }
                return copyFile(src, dst);
            }
        }
    }

    public NaviDatabase(SqlBackend backend) {
        this.backend = backend;
        initSchema();
    }

    public static NaviDatabase getInstance(Context context) {
        if (instance == null) {
            synchronized (NaviDatabase.class) {
                if (instance == null) {
                    instance = new NaviDatabase(new AndroidSqlBackend(context, DB_NAME));
                }
            }
        }
        return instance;
    }

    public static boolean hasInstance() {
        return instance != null;
    }

    public boolean isFts5Available() {
        return fts5Available;
    }

    private synchronized void initSchema() {
        backend.execSql("PRAGMA journal_mode=WAL;", null);
        backend.execSql("PRAGMA synchronous=NORMAL;", null);
        backend.execSql("PRAGMA busy_timeout=5000;", null);

        // Existing legacy tables preserved verbatim
        backend.execSql("CREATE TABLE IF NOT EXISTS profile_history(" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "user_id INTEGER, " +
                "field TEXT, " +
                "old_value TEXT, " +
                "new_value TEXT, " +
                "ts INTEGER)", null);
        backend.execSql("CREATE TABLE IF NOT EXISTS deleted_log(" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "chat_id INTEGER, " +
                "msg_id INTEGER, " +
                "sender_id INTEGER, " +
                "text TEXT, " +
                "media_path TEXT, " +
                "ts INTEGER)", null);
        backend.execSql("CREATE TABLE IF NOT EXISTS watchlist(" +
                "target_id INTEGER PRIMARY KEY, " +
                "username TEXT, " +
                "note TEXT, " +
                "active INTEGER, " +
                "ts INTEGER)", null);
        backend.execSql("CREATE TABLE IF NOT EXISTS osint_cache(" +
                "target TEXT PRIMARY KEY, " +
                "result_json TEXT, " +
                "ts INTEGER)", null);

        // NaviGram v6.0 tables
        backend.execSql("CREATE TABLE IF NOT EXISTS pending_sync(" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "endpoint TEXT NOT NULL, " +
                "payload_json TEXT NOT NULL, " +
                "content_hash TEXT NOT NULL UNIQUE, " +
                "attempts INTEGER NOT NULL DEFAULT 0, " +
                "created_at INTEGER NOT NULL)", null);
        backend.execSql("CREATE INDEX IF NOT EXISTS idx_pending_sync_created ON pending_sync(created_at ASC)", null);

        backend.execSql("CREATE TABLE IF NOT EXISTS unified_events(" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "source TEXT NOT NULL, " +
                "external_id TEXT, " +
                "author TEXT, " +
                "title TEXT, " +
                "text TEXT, " +
                "url TEXT, " +
                "content_hash TEXT NOT NULL UNIQUE, " +
                "timestamp INTEGER NOT NULL)", null);
        backend.execSql("CREATE INDEX IF NOT EXISTS idx_unified_events_ts ON unified_events(timestamp DESC)", null);
        backend.execSql("CREATE INDEX IF NOT EXISTS idx_unified_events_src_ts ON unified_events(source, timestamp DESC)", null);

        backend.execSql("CREATE TABLE IF NOT EXISTS message_edit_history(" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "dialog_id INTEGER NOT NULL, " +
                "msg_id INTEGER NOT NULL, " +
                "version INTEGER NOT NULL, " +
                "text TEXT NOT NULL, " +
                "edited_at INTEGER NOT NULL, " +
                "UNIQUE(dialog_id, msg_id, version))", null);
        backend.execSql("CREATE INDEX IF NOT EXISTS idx_edit_hist_lookup ON message_edit_history(dialog_id, msg_id, version DESC)", null);

        try {
            backend.execSql("CREATE VIRTUAL TABLE IF NOT EXISTS unified_events_fts USING fts5(" +
                    "source, author, title, text, url, " +
                    "content='unified_events', content_rowid='id')", null);
            backend.execSql("CREATE TRIGGER IF NOT EXISTS unified_events_ai AFTER INSERT ON unified_events BEGIN " +
                    "INSERT INTO unified_events_fts(rowid, source, author, title, text, url) " +
                    "VALUES (new.id, new.source, new.author, new.title, new.text, new.url); " +
                    "END", null);
            backend.execSql("CREATE TRIGGER IF NOT EXISTS unified_events_ad AFTER DELETE ON unified_events BEGIN " +
                    "INSERT INTO unified_events_fts(unified_events_fts, rowid, source, author, title, text, url) " +
                    "VALUES ('delete', old.id, old.source, old.author, old.title, old.text, old.url); " +
                    "END", null);
            backend.execSql("CREATE TRIGGER IF NOT EXISTS unified_events_au AFTER UPDATE ON unified_events BEGIN " +
                    "INSERT INTO unified_events_fts(unified_events_fts, rowid, source, author, title, text, url) " +
                    "VALUES ('delete', old.id, old.source, old.author, old.title, old.text, old.url); " +
                    "INSERT INTO unified_events_fts(rowid, source, author, title, text, url) " +
                    "VALUES (new.id, new.source, new.author, new.title, new.text, new.url); " +
                    "END", null);
            fts5Available = true;
        } catch (Exception ignored) {
            fts5Available = false;
        }
    }

    /**
     * Escapes arbitrary user text into a safe FTS5 prefix MATCH expression.
     */
    public static String safeFtsQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.trim().isEmpty()) {
            return "";
        }
        Matcher m = FTS_TOKEN_PATTERN.matcher(rawQuery);
        List<String> parts = new ArrayList<>();
        while (m.find() && parts.size() < MAX_FTS_TOKENS) {
            String token = m.group().trim();
            if (token.isEmpty()) continue;
            if (FTS_STOP_OPS.contains(token.toLowerCase(Locale.US))) {
                continue;
            }
            String escaped = token.replace("\"", "\"\"");
            parts.add("\"" + escaped + "\"*");
        }
        if (parts.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(' ');
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    public static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((input == null ? "" : input).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf((input == null ? "" : input).hashCode());
        }
    }

    // ---------- Legacy table methods preserved ----------

    public synchronized void insertProfileHistory(long userId, String field, String oldValue, String newValue) {
        if (oldValue != null && oldValue.equals(newValue)) {
            return;
        }
        backend.execSql("INSERT INTO profile_history(user_id, field, old_value, new_value, ts) VALUES(?, ?, ?, ?, ?)",
                new Object[]{userId, nonNull(field), nonNull(oldValue), nonNull(newValue), System.currentTimeMillis()});
    }

    public synchronized List<String> getProfileHistory(long userId, int limit) {
        List<String> list = new ArrayList<>();
        List<String[]> rows = backend.query(
                "SELECT field, old_value, new_value FROM profile_history WHERE user_id = ? ORDER BY ts DESC LIMIT ?",
                new String[]{String.valueOf(userId), String.valueOf(Math.max(1, limit))});
        for (String[] r : rows) {
            list.add(r[0] + ": " + r[1] + " → " + r[2]);
        }
        return list;
    }

    public synchronized void insertDeletedLog(long chatId, int msgId, long senderId, String text, String mediaPath) {
        backend.execSql("INSERT INTO deleted_log(chat_id, msg_id, sender_id, text, media_path, ts) VALUES(?, ?, ?, ?, ?, ?)",
                new Object[]{chatId, msgId, senderId, nonNull(text), nonNull(mediaPath), System.currentTimeMillis()});
    }

    public synchronized boolean isInWatchlist(long targetId) {
        List<String[]> rows = backend.query(
                "SELECT active FROM watchlist WHERE target_id = ? LIMIT 1",
                new String[]{String.valueOf(targetId)});
        return !rows.isEmpty() && "1".equals(rows.get(0)[0]);
    }

    public synchronized boolean toggleWatchlist(long targetId, String username, String note) {
        if (isInWatchlist(targetId)) {
            backend.execSql("DELETE FROM watchlist WHERE target_id = ?", new Object[]{targetId});
            return false;
        }
        backend.execSql("INSERT OR REPLACE INTO watchlist(target_id, username, note, active, ts) VALUES(?, ?, ?, 1, ?)",
                new Object[]{targetId, nonNull(username), nonNull(note), System.currentTimeMillis()});
        return true;
    }

    public synchronized List<WatchlistEntry> getAllWatchlist() {
        List<WatchlistEntry> list = new ArrayList<>();
        List<String[]> rows = backend.query(
                "SELECT target_id, username, note, active, ts FROM watchlist ORDER BY ts DESC", null);
        for (String[] r : rows) {
            list.add(new WatchlistEntry(parseLong(r[0]), r[1], r[2], parseInt(r[3]), parseLong(r[4])));
        }
        return list;
    }

    public synchronized void putOsintCache(String target, String resultJson) {
        if (target == null || target.trim().isEmpty() || resultJson == null) {
            return;
        }
        backend.execSql("INSERT OR REPLACE INTO osint_cache(target, result_json, ts) VALUES(?, ?, ?)",
                new Object[]{target.trim().toLowerCase(Locale.US), resultJson, System.currentTimeMillis()});
    }

    public synchronized OsintCacheEntry getOsintCache(String target) {
        if (target == null || target.trim().isEmpty()) {
            return null;
        }
        String key = target.trim().toLowerCase(Locale.US);
        List<String[]> rows = backend.query(
                "SELECT target, result_json, ts FROM osint_cache WHERE target = ? LIMIT 1",
                new String[]{key});
        if (rows.isEmpty()) {
            return null;
        }
        String[] r = rows.get(0);
        return new OsintCacheEntry(r[0], r[1], parseLong(r[2]));
    }

    public synchronized void clearOsintCache() {
        backend.execSql("DELETE FROM osint_cache", null);
    }

    // ---------- pending_sync ----------

    public synchronized boolean enqueuePendingSync(String endpoint, String payloadJson) {
        return enqueuePendingSync(endpoint, payloadJson, System.currentTimeMillis());
    }

    public synchronized boolean enqueuePendingSync(String endpoint, String payloadJson, long createdAtMs) {
        if (endpoint == null || endpoint.trim().isEmpty() || payloadJson == null) {
            return false;
        }
        String ep = endpoint.trim();
        String hash = sha256Hex(ep + "|" + payloadJson);
        int before = countRows("pending_sync");
        backend.execSql(
                "INSERT OR IGNORE INTO pending_sync(endpoint, payload_json, content_hash, attempts, created_at) VALUES(?, ?, ?, 0, ?)",
                new Object[]{ep, payloadJson, hash, createdAtMs});
        int after = countRows("pending_sync");
        trimPendingSyncLimit();
        return after > before;
    }

    private void trimPendingSyncLimit() {
        int count = countRows("pending_sync");
        if (count > PENDING_SYNC_LIMIT) {
            int excess = count - PENDING_SYNC_LIMIT;
            backend.execSql(
                    "DELETE FROM pending_sync WHERE id IN (SELECT id FROM pending_sync ORDER BY created_at ASC, id ASC LIMIT ?)",
                    new Object[]{excess});
        }
    }

    public synchronized List<PendingSyncRecord> peekPendingSync(int limit) {
        List<PendingSyncRecord> out = new ArrayList<>();
        List<String[]> rows = backend.query(
                "SELECT id, endpoint, payload_json, content_hash, attempts, created_at FROM pending_sync ORDER BY created_at ASC, id ASC LIMIT ?",
                new String[]{String.valueOf(Math.max(1, limit))});
        for (String[] r : rows) {
            out.add(new PendingSyncRecord(parseLong(r[0]), r[1], r[2], r[3], parseInt(r[4]), parseLong(r[5])));
        }
        return out;
    }

    public synchronized void markPendingSyncSuccess(long id) {
        backend.execSql("DELETE FROM pending_sync WHERE id = ?", new Object[]{id});
    }

    public synchronized void incrementPendingSyncAttempt(long id) {
        backend.execSql("UPDATE pending_sync SET attempts = attempts + 1 WHERE id = ?", new Object[]{id});
        backend.execSql("DELETE FROM pending_sync WHERE id = ? AND attempts >= 10", new Object[]{id});
    }

    // ---------- unified_events + FTS5 ----------

    public synchronized boolean hasUnifiedEventHash(String contentHash) {
        if (contentHash == null || contentHash.isEmpty()) {
            return false;
        }
        List<String[]> rows = backend.query(
                "SELECT 1 FROM unified_events WHERE content_hash = ? LIMIT 1",
                new String[]{contentHash});
        return !rows.isEmpty();
    }

    public synchronized boolean insertUnifiedEvent(String source, String externalId, String author, String title,
                                                     String text, String url, String contentHash, long timestamp) {
        String normSource = nonNull(source).toLowerCase(Locale.US);
        if (normSource.isEmpty()) {
            normSource = "other";
        }
        String hash = (contentHash == null || contentHash.isEmpty())
                ? sha256Hex(normSource + "|" + nonNull(externalId) + "|" + nonNull(author) + "|" + nonNull(title) + "|" + nonNull(text) + "|" + nonNull(url))
                : contentHash;
        if (hasUnifiedEventHash(hash)) {
            return false;
        }
        backend.execSql(
                "INSERT OR IGNORE INTO unified_events(source, external_id, author, title, text, url, content_hash, timestamp) VALUES(?, ?, ?, ?, ?, ?, ?, ?)",
                new Object[]{normSource, nonNull(externalId), nonNull(author), nonNull(title), nonNull(text), nonNull(url), hash, timestamp});
        return hasUnifiedEventHash(hash);
    }

    public synchronized boolean updateUnifiedEventText(long id, String newTitle, String newText) {
        backend.execSql("UPDATE unified_events SET title = ?, text = ? WHERE id = ?",
                new Object[]{nonNull(newTitle), nonNull(newText), id});
        return true;
    }

    public synchronized boolean deleteUnifiedEvent(long id) {
        backend.execSql("DELETE FROM unified_events WHERE id = ?", new Object[]{id});
        return true;
    }

    public synchronized List<UnifiedEventRecord> queryUnifiedEvents(String sourceFilter, String rawQuery, int limit) {
        int lim = Math.max(1, Math.min(limit, 200));
        String src = sourceFilter == null ? "" : sourceFilter.trim().toLowerCase(Locale.US);
        boolean filterSource = !src.isEmpty() && !"all".equals(src);
        String q = rawQuery == null ? "" : rawQuery.trim();
        String fts = safeFtsQuery(q);

        List<String[]> rows;
        if (!fts.isEmpty() && fts5Available) {
            try {
                if (filterSource) {
                    rows = backend.query(
                            "SELECT e.id, e.source, e.external_id, e.author, e.title, e.text, e.url, e.content_hash, e.timestamp " +
                                    "FROM unified_events e JOIN unified_events_fts f ON e.id = f.rowid " +
                                    "WHERE unified_events_fts MATCH ? AND e.source = ? " +
                                    "ORDER BY e.timestamp DESC LIMIT ?",
                            new String[]{fts, src, String.valueOf(lim)});
                } else {
                    rows = backend.query(
                            "SELECT e.id, e.source, e.external_id, e.author, e.title, e.text, e.url, e.content_hash, e.timestamp " +
                                    "FROM unified_events e JOIN unified_events_fts f ON e.id = f.rowid " +
                                    "WHERE unified_events_fts MATCH ? " +
                                    "ORDER BY e.timestamp DESC LIMIT ?",
                            new String[]{fts, String.valueOf(lim)});
                }
            } catch (Exception e) {
                rows = queryUnifiedEventsLikeFallback(filterSource, src, q, lim);
            }
        } else if (!q.isEmpty()) {
            rows = queryUnifiedEventsLikeFallback(filterSource, src, q, lim);
        } else if (filterSource) {
            rows = backend.query(
                    "SELECT id, source, external_id, author, title, text, url, content_hash, timestamp " +
                            "FROM unified_events WHERE source = ? ORDER BY timestamp DESC LIMIT ?",
                    new String[]{src, String.valueOf(lim)});
        } else {
            rows = backend.query(
                    "SELECT id, source, external_id, author, title, text, url, content_hash, timestamp " +
                            "FROM unified_events ORDER BY timestamp DESC LIMIT ?",
                    new String[]{String.valueOf(lim)});
        }

        List<UnifiedEventRecord> out = new ArrayList<>(rows.size());
        for (String[] r : rows) {
            out.add(new UnifiedEventRecord(
                    parseLong(r[0]), r[1], r[2], r[3], r[4], r[5], r[6], r[7], parseLong(r[8])));
        }
        return out;
    }

    private List<String[]> queryUnifiedEventsLikeFallback(boolean filterSource, String src, String q, int lim) {
        String like = "%" + q + "%";
        if (filterSource) {
            return backend.query(
                    "SELECT id, source, external_id, author, title, text, url, content_hash, timestamp " +
                            "FROM unified_events WHERE source = ? AND (title LIKE ? OR text LIKE ? OR author LIKE ? OR url LIKE ?) " +
                            "ORDER BY timestamp DESC LIMIT ?",
                    new String[]{src, like, like, like, like, String.valueOf(lim)});
        }
        return backend.query(
                "SELECT id, source, external_id, author, title, text, url, content_hash, timestamp " +
                        "FROM unified_events WHERE title LIKE ? OR text LIKE ? OR author LIKE ? OR url LIKE ? " +
                        "ORDER BY timestamp DESC LIMIT ?",
                new String[]{like, like, like, like, String.valueOf(lim)});
    }

    // ---------- message_edit_history ----------

    public synchronized void recordMessageEdit(long dialogId, int msgId, String text, long editedAt) {
        if (text == null) {
            return;
        }
        String clamped = text.length() > EDIT_HISTORY_MAX_CHARS
                ? text.substring(0, EDIT_HISTORY_MAX_CHARS)
                : text;
        List<String[]> latest = backend.query(
                "SELECT version, text FROM message_edit_history WHERE dialog_id = ? AND msg_id = ? ORDER BY version DESC LIMIT 1",
                new String[]{String.valueOf(dialogId), String.valueOf(msgId)});
        int nextVersion = 1;
        if (!latest.isEmpty()) {
            if (clamped.equals(latest.get(0)[1])) {
                return;
            }
            nextVersion = parseInt(latest.get(0)[0]) + 1;
        }
        backend.execSql(
                "INSERT OR REPLACE INTO message_edit_history(dialog_id, msg_id, version, text, edited_at) VALUES(?, ?, ?, ?, ?)",
                new Object[]{dialogId, msgId, nextVersion, clamped, editedAt});
        backend.execSql(
                "DELETE FROM message_edit_history WHERE dialog_id = ? AND msg_id = ? AND id NOT IN (" +
                        "SELECT id FROM message_edit_history WHERE dialog_id = ? AND msg_id = ? ORDER BY version DESC LIMIT ?)",
                new Object[]{dialogId, msgId, dialogId, msgId, EDIT_HISTORY_MAX_VERSIONS});
    }

    public synchronized List<EditVersionRecord> getMessageEditHistory(long dialogId, int msgId) {
        List<EditVersionRecord> out = new ArrayList<>();
        List<String[]> rows = backend.query(
                "SELECT dialog_id, msg_id, version, text, edited_at FROM message_edit_history " +
                        "WHERE dialog_id = ? AND msg_id = ? ORDER BY version DESC LIMIT ?",
                new String[]{String.valueOf(dialogId), String.valueOf(msgId), String.valueOf(EDIT_HISTORY_MAX_VERSIONS)});
        for (String[] r : rows) {
            out.add(new EditVersionRecord(parseLong(r[0]), parseInt(r[1]), parseInt(r[2]), r[3], parseLong(r[4])));
        }
        return out;
    }

    // ---------- retention / maintenance / portability ----------

    public synchronized void runRetentionCleanup(long nowMs) {
        long eventsCutoff = nowMs - EVENTS_RETENTION_MS;
        long osintCutoff = nowMs - OSINT_CACHE_RETENTION_MS;
        backend.execSql("DELETE FROM unified_events WHERE timestamp < ?", new Object[]{eventsCutoff});
        backend.execSql("DELETE FROM osint_cache WHERE ts < ?", new Object[]{osintCutoff});
        trimPendingSyncLimit();
    }

    public synchronized int countRows(String tableName) {
        if (!ALLOWED_COUNT_TABLES.contains(tableName)) {
            return 0;
        }
        List<String[]> rows = backend.query("SELECT COUNT(*) FROM " + tableName, null);
        return rows.isEmpty() ? 0 : parseInt(rows.get(0)[0]);
    }

    public synchronized void clearAll() {
        backend.beginTransaction();
        try {
            backend.execSql("DELETE FROM profile_history", null);
            backend.execSql("DELETE FROM deleted_log", null);
            backend.execSql("DELETE FROM watchlist", null);
            backend.execSql("DELETE FROM osint_cache", null);
            backend.execSql("DELETE FROM pending_sync", null);
            backend.execSql("DELETE FROM unified_events", null);
            backend.execSql("DELETE FROM message_edit_history", null);
            backend.setTransactionSuccessful();
        } finally {
            backend.endTransaction();
        }
    }

    public synchronized boolean vacuumInto(File dst) {
        return backend.vacuumInto(dst);
    }

    public synchronized File getDatabaseFile() {
        return backend.getDatabaseFile();
    }

    public synchronized boolean closeAndReplaceDatabase(File validatedNewDb) {
        if (validatedNewDb == null || !validatedNewDb.exists() || validatedNewDb.length() == 0) {
            return false;
        }
        File target = backend.getDatabaseFile();
        if (target == null) {
            return false;
        }
        backend.close();
        File wal = new File(target.getAbsolutePath() + "-wal");
        File shm = new File(target.getAbsolutePath() + "-shm");
        File backupOld = new File(target.getAbsolutePath() + ".bak_tmp");
        try {
            if (target.exists() && !target.renameTo(backupOld)) {
                copyFile(target, backupOld);
            }
            if (wal.exists()) //noinspection ResultOfMethodCallIgnored
                wal.delete();
            if (shm.exists()) //noinspection ResultOfMethodCallIgnored
                shm.delete();

            if (!copyFile(validatedNewDb, target)) {
                if (backupOld.exists()) {
                    copyFile(backupOld, target);
                }
                return false;
            }
            if (backupOld.exists()) //noinspection ResultOfMethodCallIgnored
                backupOld.delete();
            backend.reopen();
            initSchema();
            return true;
        } catch (Exception e) {
            if (backupOld.exists()) {
                copyFile(backupOld, target);
            }
            try {
                backend.reopen();
            } catch (Exception ignored) {
            }
            return false;
        }
    }

    public synchronized void closeAndDeleteDatabase(Context context) {
        File dbFile = backend.getDatabaseFile();
        try {
            backend.close();
        } catch (Exception ignored) {
        }
        if (dbFile != null) {
            deleteQuietly(dbFile);
            deleteQuietly(new File(dbFile.getAbsolutePath() + "-wal"));
            deleteQuietly(new File(dbFile.getAbsolutePath() + "-shm"));
            deleteQuietly(new File(dbFile.getAbsolutePath() + "-journal"));
        }
        if (context != null) {
            try {
                context.deleteDatabase(DB_NAME);
            } catch (Exception ignored) {
            }
        }
        synchronized (NaviDatabase.class) {
            instance = null;
        }
    }

    private static void deleteQuietly(File f) {
        try {
            if (f != null && f.exists()) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        } catch (Exception ignored) {
        }
    }

    private static boolean copyFile(File src, File dst) {
        try (FileInputStream fis = new FileInputStream(src);
             FileOutputStream fos = new FileOutputStream(dst)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) > 0) {
                fos.write(buf, 0, n);
            }
            fos.flush();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    private static long parseLong(String s) {
        if (s == null || s.isEmpty()) return 0L;
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static int parseInt(String s) {
        if (s == null || s.isEmpty()) return 0;
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public static List<String> emptyStringList() {
        return Collections.emptyList();
    }
}
