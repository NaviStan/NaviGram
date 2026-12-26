# NaviBridge v6.0

Portable FastAPI companion backend for **NaviGram v6.0** (Unified Hub + Lean Core + Server Bridge). Runs on **Termux**, **Linux**, **Docker**, or **Cloud Run**.

## Quick Start (Termux / Linux)

```bash
cd navi_bridge
cp config.example.json config.json
# Edit config.json: set navi_token and optional GEMINI_API_KEY / OPENROUTER_API_KEY / OLLAMA URLs
pip install -r requirements.txt
chmod +x start_bridge.sh
./start_bridge.sh
```

## Self-Test & Automated Tests

```bash
python3 navi_bridge/navi_bridge.py --selftest
python3 -m unittest discover -s navi_bridge -p "test_*.py" -v
```

## Docker / Cloud Run

```bash
docker build -t navibridge:6.0 ./navi_bridge
docker run -p 8090:8090 -e NAVI_BRIDGE_TOKEN="replace-me" -v "$(pwd)/data:/app/data" navibridge:6.0
```

## Security & Android Profile Notes
- **Local (`http://127.0.0.1:8090`)**: permitted over cleartext loopback (works even in Airplane Mode on Termux).
- **LAN**: Android Network Security Config blocks cleartext HTTP to non-loopback hosts; wrap with HTTPS (Caddy/Nginx/Cloudflare Tunnel) or WireGuard/VPN TLS.
- **Cloud**: strictly `https://` with strong `X-NAVI-Token` (verified via `hmac.compare_digest`).
- **AI Cascade**: `PRIMARY_OLLAMA_URL` → `LOCAL_OLLAMA_URL` → `GEMINI_API_KEY` (`gemini-3.5-flash-lite` via `x-goog-api-key`) → `OPENROUTER_API_KEY` → offline SQLite FTS5.
