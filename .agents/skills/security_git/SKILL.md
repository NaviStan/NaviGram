---
name: security_git
description: Настройка .gitignore и проверка отсутствия секретов в репозитории.
---

# Security & Git Hygiene
1. Обновить `.gitignore`: гарантировать исключение `*.jks`, `*.keystore`, `local.properties`, `google-services.json`, `.env`, `bridge_defaults.enc`.
2. Перед коммитом проверять репозиторий командой:
   `git grep -E "(bot_token|admin_chat_id|api_key)\s*=\s*['\"][A-Za-z0-9:_-]{20,}"`
   чтобы убедиться в отсутствии реальных секретов в коде.
