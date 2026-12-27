# AGENTS.md — Правила разработки NaviGram v6

## База и архитектура
- Репозиторий: `NaviStan/NaviGram` (форк NullcoreGram → AyuGram + Nagram).
- Все существующие функции NullcoreGram (Ghost Mode, WebProxy, локальное сохранение истории удалённых и изменённых сообщений) **сохраняются и интегрируются**, а не переписываются с нуля.
- Целевые устройства:
  - **Ulefone Note 16 Pro** (Unisoc T606, 8 ГБ ОЗУ, `arm64-v8a`)
  - **Redmi 14C** (Helio G81-Ultra, 4 ГБ или 8 ГБ ОЗУ, `arm64-v8a`)
  - **Центральный узел (`full`)**: Ulefone Armor 24 Pro (`arm64-v8a`)
- `minSdk = 26`, ABI: `arm64-v8a`.

## Жёсткие правила
1. Не начинать изменения кода до утверждения `.agents/Technical_Specification.md` («Approved»).
2. Никогда не коммитить секреты (`*.jks`, `*.keystore`, `local.properties`, `google-services.json`, `.env`).
3. После каждого шага давать краткий отчёт: «Сделано / следующий шаг».
4. Весь UI модуля `NaviEngine` строится программно без добавления новых XML-разметок и без сторонних Gradle-зависимостей.

## Flavors (`dimension "tier"`)
- `full`: полный UI (Tactical Dark, компактный нижний бар), FTS5-индексация, OSINT/Watchlist, AI Hub (OpenRouter с `max_tokens = 2048` + обработка HTTP 402, Gemini API).
- `lite`: облегчённый UI и `DeviceProfile` по `ActivityManager.MemoryInfo.totalMem`:
  - `<= 4 ГБ` (Redmi 14C 4 ГБ) → **Ultra-Lite** (отключение лишних анимаций, автозагрузки медиа, превью стикеров, локального FTS5).
  - `>= 6 ГБ` (Note 16 Pro / Redmi 14C 8 ГБ) → **стандартный Lite** (без полного FTS5).

## SQLite (`navi_engine.db`)
- `PRAGMA auto_vacuum = INCREMENTAL;` — выполняется **до** `CREATE TABLE`.
- `PRAGMA journal_mode = WAL;` — при открытии БД.
- FTS5 виртуальная таблица + триггеры `INSERT`/`UPDATE`/`DELETE` (активно в `full`).
- Локальное сохранение истории: при удалении `is_deleted = 1` (строка не удаляется), при редактировании — сохранение `old_text`.
- Автоочистка медиа-кэша старше 3 дней, кроме записей с `is_deleted = 1`.
