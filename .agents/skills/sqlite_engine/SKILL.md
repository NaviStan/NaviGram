---
name: sqlite_engine
description: Модернизация navi_engine.db (WAL, auto_vacuum INCREMENTAL до CREATE TABLE, FTS5 + триггеры, история правок и автоочистка кэша).
---

# SQLite Engine (`navi_engine.db`)
1. В `NaviDatabase.java`:
   - В `onConfigure` / `onCreate` выполнить `PRAGMA auto_vacuum = INCREMENTAL;` **строго до** создания таблиц (`CREATE TABLE`).
   - Включить `PRAGMA journal_mode = WAL;` при открытии.
   - Добавить таблицу `message_history` (`id`, `chat_id`, `msg_id`, `sender_id`, `text`, `old_text`, `media_path`, `is_deleted`, `ts`) и `edit_history`.
   - Для `full` создать виртуальную таблицу `messages_fts USING fts5(...)` и триггеры `AFTER INSERT`, `AFTER UPDATE`, `AFTER DELETE`.
   - Реализовать метод `cleanupOldMediaCache(Context, int days)` — удалять файлы кэша старше 3 дней, пропуская пути, привязанные к `is_deleted = 1`.
