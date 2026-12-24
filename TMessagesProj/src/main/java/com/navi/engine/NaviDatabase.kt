package com.navi.engine

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.util.regex.Pattern

class NaviDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    companion object {
        const val DB_NAME = "navi_local.db"
        private const val DB_VERSION = 1

        @Volatile
        private var instance: NaviDatabase? = null

        @JvmStatic
        fun getInstance(context: Context): NaviDatabase =
            instance ?: synchronized(this) {
                instance ?: NaviDatabase(context).also { instance = it }
            }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS tracked_accounts (
                user_id INTEGER PRIMARY KEY,
                username TEXT,
                first_name TEXT,
                last_name TEXT,
                bio TEXT,
                tag TEXT,
                added_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS profile_history (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER NOT NULL,
                field TEXT NOT NULL,
                old_value TEXT,
                new_value TEXT,
                changed_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS online_log (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER NOT NULL,
                status TEXT NOT NULL,
                timestamp INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS interaction_graph (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                chat_id INTEGER NOT NULL,
                from_user_id INTEGER NOT NULL,
                to_user_id INTEGER NOT NULL,
                interaction_type TEXT NOT NULL,
                message_id INTEGER,
                timestamp INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS radar_rules (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                pattern TEXT NOT NULL,
                is_regex INTEGER NOT NULL DEFAULT 0,
                enabled INTEGER NOT NULL DEFAULT 1,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS radar_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                chat_id INTEGER NOT NULL,
                user_id INTEGER NOT NULL,
                message_id INTEGER,
                text TEXT NOT NULL,
                matched_rule TEXT,
                is_deleted INTEGER NOT NULL DEFAULT 0,
                timestamp INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE VIRTUAL TABLE IF NOT EXISTS radar_logs_fts
            USING fts5(text, matched_rule, content='radar_logs', content_rowid='id')
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS radar_logs_ai AFTER INSERT ON radar_logs BEGIN
                INSERT INTO radar_logs_fts(rowid, text, matched_rule)
                VALUES (new.id, new.text, new.matched_rule);
            END;
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS radar_logs_ad AFTER DELETE ON radar_logs BEGIN
                INSERT INTO radar_logs_fts(radar_logs_fts, rowid, text, matched_rule)
                VALUES ('delete', old.id, old.text, old.matched_rule);
            END;
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS osint_results (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                query TEXT NOT NULL,
                target_user_id INTEGER,
                response_json TEXT NOT NULL,
                timestamp INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }

    fun isTracked(userId: Long): Boolean {
        readableDatabase.rawQuery(
            "SELECT 1 FROM tracked_accounts WHERE user_id = ? LIMIT 1",
            arrayOf(userId.toString())
        ).use { return it.moveToFirst() }
    }

    fun toggleTrackedAccount(
        userId: Long,
        username: String?,
        firstName: String?,
        lastName: String?,
        bio: String? = null,
        tag: String? = "tracked"
    ): Boolean {
        return if (isTracked(userId)) {
            writableDatabase.delete("tracked_accounts", "user_id = ?", arrayOf(userId.toString()))
            false
        } else {
            val cv = ContentValues().apply {
                put("user_id", userId)
                put("username", username ?: "")
                put("first_name", firstName ?: "")
                put("last_name", lastName ?: "")
                put("bio", bio ?: "")
                put("tag", tag ?: "tracked")
                put("added_at", System.currentTimeMillis())
            }
            writableDatabase.insertWithOnConflict("tracked_accounts", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            true
        }
    }

    fun logProfileChange(userId: Long, field: String, oldValue: String?, newValue: String?) {
        if (oldValue == newValue) return
        val cv = ContentValues().apply {
            put("user_id", userId)
            put("field", field)
            put("old_value", oldValue ?: "")
            put("new_value", newValue ?: "")
            put("changed_at", System.currentTimeMillis())
        }
        writableDatabase.insert("profile_history", null, cv)
    }

    fun logOnlineStatus(userId: Long, status: String) {
        val cv = ContentValues().apply {
            put("user_id", userId)
            put("status", status)
            put("timestamp", System.currentTimeMillis())
        }
        writableDatabase.insert("online_log", null, cv)
    }

    fun logInteraction(chatId: Long, fromUserId: Long, toUserId: Long, type: String, messageId: Int) {
        val cv = ContentValues().apply {
            put("chat_id", chatId)
            put("from_user_id", fromUserId)
            put("to_user_id", toUserId)
            put("interaction_type", type)
            put("message_id", messageId)
            put("timestamp", System.currentTimeMillis())
        }
        writableDatabase.insert("interaction_graph", null, cv)
    }

    fun addRadarRule(pattern: String, isRegex: Boolean): Long {
        val cv = ContentValues().apply {
            put("pattern", pattern)
            put("is_regex", if (isRegex) 1 else 0)
            put("enabled", 1)
            put("created_at", System.currentTimeMillis())
        }
        return writableDatabase.insert("radar_rules", null, cv)
    }

    fun logRadarMatch(chatId: Long, userId: Long, messageId: Int, text: String, matchedRule: String?, isDeleted: Boolean) {
        val cv = ContentValues().apply {
            put("chat_id", chatId)
            put("user_id", userId)
            put("message_id", messageId)
            put("text", text)
            put("matched_rule", matchedRule ?: "")
            put("is_deleted", if (isDeleted) 1 else 0)
            put("timestamp", System.currentTimeMillis())
        }
        writableDatabase.insert("radar_logs", null, cv)
    }

    fun evaluateRadarRules(chatId: Long, userId: Long, messageId: Int, text: String): String? {
        if (text.isBlank()) return null
        readableDatabase.rawQuery("SELECT pattern, is_regex FROM radar_rules WHERE enabled = 1", null).use { c ->
            while (c.moveToNext()) {
                val pattern = c.getString(0) ?: continue
                val isRegex = c.getInt(1) == 1
                val matched = try {
                    if (isRegex) Pattern.compile(pattern, Pattern.CASE_INSENSITIVE).matcher(text).find()
                    else text.contains(pattern, ignoreCase = true)
                } catch (_: Exception) {
                    false
                }
                if (matched) {
                    logRadarMatch(chatId, userId, messageId, text, pattern, false)
                    return pattern
                }
            }
        }
        return null
    }

    fun searchRadarFts(query: String, limit: Int = 50): List<String> {
        val results = mutableListOf<String>()
        if (query.isBlank()) return results
        val sql = """
            SELECT r.chat_id, r.user_id, r.text, r.matched_rule, r.is_deleted, r.timestamp
            FROM radar_logs r
            JOIN radar_logs_fts f ON r.id = f.rowid
            WHERE radar_logs_fts MATCH ?
            ORDER BY r.timestamp DESC
            LIMIT ?
        """.trimIndent()
        try {
            readableDatabase.rawQuery(sql, arrayOf(query, limit.toString())).use { c ->
                while (c.moveToNext()) {
                    val tag = if (c.getInt(4) == 1) "[УДАЛЕНО]" else "[РАДАР:${c.getString(3)}]"
                    results.add("$tag chat=${c.getLong(0)} user=${c.getLong(1)}: ${c.getString(2)}")
                }
            }
        } catch (_: Exception) {
            // Fallback to LIKE if FTS syntax is invalid
            readableDatabase.rawQuery(
                "SELECT chat_id, user_id, text, matched_rule, is_deleted FROM radar_logs WHERE text LIKE ? ORDER BY timestamp DESC LIMIT ?",
                arrayOf("%$query%", limit.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val tag = if (c.getInt(4) == 1) "[УДАЛЕНО]" else "[РАДАР:${c.getString(3)}]"
                    results.add("$tag chat=${c.getLong(0)} user=${c.getLong(1)}: ${c.getString(2)}")
                }
            }
        }
        return results
    }

    fun exportRadarLogsToJson(): String {
        val arr = JSONArray()
        readableDatabase.rawQuery(
            "SELECT id, chat_id, user_id, message_id, text, matched_rule, is_deleted, timestamp FROM radar_logs ORDER BY timestamp DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val obj = JSONObject().apply {
                    put("id", c.getLong(0))
                    put("chat_id", c.getLong(1))
                    put("user_id", c.getLong(2))
                    put("message_id", c.getInt(3))
                    put("text", c.getString(4))
                    put("matched_rule", c.getString(5))
                    put("is_deleted", c.getInt(6) == 1)
                    put("timestamp", c.getLong(7))
                }
                arr.put(obj)
            }
        }
        return arr.toString(2)
    }

    fun saveOsintResult(query: String, targetUserId: Long, responseJson: String) {
        val cv = ContentValues().apply {
            put("query", query)
            put("target_user_id", targetUserId)
            put("response_json", responseJson)
            put("timestamp", System.currentTimeMillis())
        }
        writableDatabase.insert("osint_results", null, cv)
    }

    fun buildDossierSummary(userId: Long): String {
        val sb = StringBuilder()
        sb.append("ID: ").append(userId).append("\n")
        sb.append("Трекер: ").append(if (isTracked(userId)) "АКТИВЕН" else "не отслеживается").append("\n\n")

        sb.append("— История профиля —\n")
        readableDatabase.rawQuery(
            "SELECT field, old_value, new_value FROM profile_history WHERE user_id = ? ORDER BY changed_at DESC LIMIT 10",
            arrayOf(userId.toString())
        ).use { c ->
            if (!c.moveToFirst()) {
                sb.append("Нет записей\n")
            } else {
                do {
                    sb.append("• ${c.getString(0)}: ${c.getString(1)} → ${c.getString(2)}\n")
                } while (c.moveToNext())
            }
        }

        sb.append("\n— Лог онлайна (последние 5) —\n")
        readableDatabase.rawQuery(
            "SELECT status, timestamp FROM online_log WHERE user_id = ? ORDER BY timestamp DESC LIMIT 5",
            arrayOf(userId.toString())
        ).use { c ->
            if (!c.moveToFirst()) {
                sb.append("Нет записей\n")
            } else {
                do {
                    sb.append("• ${c.getString(0)} (${c.getLong(1)})\n")
                } while (c.moveToNext())
            }
        }

        sb.append("\n— Взаимодействия —\n")
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM interaction_graph WHERE from_user_id = ? OR to_user_id = ?",
            arrayOf(userId.toString(), userId.toString())
        ).use { c ->
            val count = if (c.moveToFirst()) c.getInt(0) else 0
            sb.append("Всего связей в графе: $count\n")
        }

        sb.append("\n— OSINT кэш —\n")
        readableDatabase.rawQuery(
            "SELECT query, response_json FROM osint_results WHERE target_user_id = ? ORDER BY timestamp DESC LIMIT 3",
            arrayOf(userId.toString())
        ).use { c ->
            if (!c.moveToFirst()) {
                sb.append("Нет данных OSINT\n")
            } else {
                do {
                    sb.append("• [${c.getString(0)}]: ${c.getString(1).take(300)}\n")
                } while (c.moveToNext())
            }
        }
        return sb.toString()
    }

    fun panicWipe() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("tracked_accounts", null, null)
            db.delete("profile_history", null, null)
            db.delete("online_log", null, null)
            db.delete("interaction_graph", null, null)
            db.delete("radar_rules", null, null)
            db.delete("radar_logs", null, null)
            db.delete("osint_results", null, null)
            db.execSQL("INSERT INTO radar_logs_fts(radar_logs_fts) VALUES('rebuild')")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        db.execSQL("VACUUM")
    }
}
