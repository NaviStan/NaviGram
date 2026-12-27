# Technical Specification — NaviGram v6 (Full & Lite)

## 1. Обзор
Модернизация `NaviStan/NaviGram` (наследник NullcoreGram → AyuGram + Nagram) с разделением на два productFlavor (`full` и `lite`), оптимизацией под **Ulefone Note 16 Pro (8 ГБ)** и **Redmi 14C (4/8 ГБ)**, обновлением SQLite (`navi_engine.db`) и доработкой AI Hub (OpenRouter + Gemini). Все существующие функции NullcoreGram (Ghost Mode, WebProxy, локальная история удалений и правок) сохраняются.

---

## 2. Карта изменений по файлам

### 2.1. Gradle и CI
- `TMessagesProj/build.gradle`:
  - `minSdkVersion 26`.
  - `flavorDimensions "version", "tier"` (или добавление dimension `"tier"` с flavors `full` и `lite`).
  - `productFlavors`:
    - `full { dimension "tier"; buildConfigField "boolean", "IS_LITE", "false"; buildConfigField "boolean", "ENABLE_FTS5", "true" }`
    - `lite { dimension "tier"; buildConfigField "boolean", "IS_LITE", "true"; buildConfigField "boolean", "ENABLE_FTS5", "false" }`
  - `sourceSets` для `full` (`src/full/java`) и `lite` (`src/lite/java`).
  - Регистрация удобных алиасов задач `assembleFullRelease` (→ `assemblePublicFullRelease`) и `assembleLiteRelease` (→ `assemblePublicLiteRelease`).
- `.github/workflows/build.yml`:
  - Обновление шага сборки для поддержки `full` и `lite` (`arm64-v8a`) и выгрузки артефактов `NaviGram-full-arm64.apk` и `NaviGram-lite-arm64.apk`.

### 2.2. Профиль устройства (`DeviceProfile`)
- **Новый файл** `TMessagesProj/src/main/java/org/telegram/ui/NaviEngine/NaviDeviceProfile.java`:
  - Чтение `ActivityManager.MemoryInfo.totalMem`.
  - Режимы:
    - `ULTRA_LITE` (`BuildConfig.IS_LITE && totalMem <= 4.5 ГБ` — Redmi 14C 4 ГБ): отключение тяжёлых анимаций, автозагрузки медиа, превью стикеров, локального FTS5 и компактного нижнего бара по умолчанию.
    - `STANDARD_LITE` (`BuildConfig.IS_LITE && totalMem > 4.5 ГБ` — Note 16 Pro / Redmi 14C 8 ГБ): облегчённый UI без локального FTS5.
    - `FULL` (`!BuildConfig.IS_LITE` — Armor 24 Pro): полный UI (Tactical Dark, нижний бар, FTS5, OSINT/Watchlist, AI Hub).
  - Метод `applyIfNeeded(Context)` для применения настроек Lite/Ultra-Lite при первом запуске.

### 2.3. SQLite Engine (`navi_engine.db`)
- **Изменение** `TMessagesProj/src/main/java/org/telegram/ui/NaviEngine/NaviDatabase.java`:
  - Выполнение `PRAGMA auto_vacuum = INCREMENTAL;` **до** `CREATE TABLE` в `onCreate()`.
  - `PRAGMA journal_mode = WAL;` при открытии БД (`onConfigure` / `onOpen`).
  - Таблица `message_history(id INTEGER PRIMARY KEY AUTOINCREMENT, chat_id INTEGER, msg_id INTEGER, sender_id INTEGER, text TEXT, old_text TEXT, media_path TEXT, is_deleted INTEGER DEFAULT 0, ts INTEGER)`.
  - В `full` (`BuildConfig.ENABLE_FTS5`): виртуальная таблица `messages_fts USING fts5(text, content='message_history', content_rowid='id')` + триггеры `AFTER INSERT`, `AFTER UPDATE`, `AFTER DELETE`.
  - Методы `markMessageDeleted(chatId, msgId, ...)` (`is_deleted = 1` без удаления строки), `logMessageEdit(chatId, msgId, oldText, newText)`, `searchFts(query, limit)` и `cleanupMediaCacheOlderThan(Context, 3)` (удаление кэша старше 3 дней, исключая файлы записей с `is_deleted = 1`).

### 2.4. AI Hub (OpenRouter + Gemini)
- **Изменение** `TMessagesProj/src/main/java/org/telegram/ui/NaviEngine/NaviAiClient.java`:
  - В `callOpenRouter(...)`: обязательное поле `body.put("max_tokens", 2048);`.
  - В `formatHttpError(int code, String body)`: добавить `case 402:` → возвращать `"Недостаточно кредитов, уменьшите max_tokens"`.

### 2.5. Безопасность Git
- **Изменение** `.gitignore`:
  - Гарантированное исключение: `bridge_defaults.enc`, `*.jks`, `*.keystore`, `local.properties`, `google-services.json`, `.env`.
- Проверка `git grep` на отсутствие реальных секретов перед коммитом.
