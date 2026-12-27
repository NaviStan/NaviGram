---
name: ai_hub
description: Обновление NaviAiClient для OpenRouter (max_tokens=2048, обработка HTTP 402) и Gemini API.
---

# AI Hub (OpenRouter + Gemini)
1. В `NaviAiClient.java`:
   - В запросах к OpenRouter (`/api/v1/chat/completions`) обязательно передавать `"max_tokens": 2048` в JSON-теле.
   - В `formatHttpError(int code, String body)` добавить явную обработку `case 402:` → возвращать `"Недостаточно кредитов, уменьшите max_tokens"`, без краша.
   - Сохранить `x-goog-api-key` в заголовке для Google Gemini API.
