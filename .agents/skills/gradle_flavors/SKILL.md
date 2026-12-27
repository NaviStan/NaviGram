---
name: gradle_flavors
description: Настройка productFlavors full и lite (dimension "tier"), minSdk=26, arm64-v8a и разделение sourceSets.
---

# Gradle Flavors (`full` / `lite`)
1. В `TMessagesProj/build.gradle`:
   - Установить `minSdkVersion 26`.
   - Добавить `flavorDimensions "version", "tier"` (или `tier` с `full` и `lite`, сохраняя совместимость с `public`).
   - Описать `productFlavors`:
     - `full` (`dimension "tier"`, `buildConfigField "boolean", "IS_LITE", "false"`).
     - `lite` (`dimension "tier"`, `buildConfigField "boolean", "IS_LITE", "true"`, `applicationIdSuffix ".lite"` опционально или единый `com.navi.navigram`).
   - Настроить `sourceSets` для `full` и `lite` (`src/full/java`, `src/lite/java`) для изоляции профилей.
   - Сохранить `ndkVersion = "27.2.12479018"` и безопасный fallback подписи на `signingConfigs.debug`.
