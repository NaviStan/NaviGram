---
name: telegram_hooks
description: Интеграция DeviceProfile (Ultra-Lite / Lite / Full) и сохранение существующих хуков NullcoreGram.
---

# Telegram Hooks & DeviceProfile
1. Создать `NaviDeviceProfile.java` в `org.telegram.ui.NaviEngine`:
   - Определять объём ОЗУ через `ActivityManager.MemoryInfo.totalMem`.
   - Если `BuildConfig.IS_LITE` и `totalMem <= 4 ГБ` → `ULTRA_LITE` (отключение анимаций, автозагрузки медиа, превью стикеров, локального FTS5).
   - Если `BuildConfig.IS_LITE` и `totalMem > 4 ГБ` → `STANDARD_LITE` (без полного FTS5).
   - Если `!BuildConfig.IS_LITE` → `FULL`.
2. Применять профиль при старте приложения и сохранять все существующие хуки NullcoreGram (Ghost Mode, WebProxy, анти-удаление).
