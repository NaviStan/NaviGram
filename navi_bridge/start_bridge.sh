#!/usr/bin/env bash
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$DIR"

HOST="${NAVI_HOST:-127.0.0.1}"
PORT="${NAVI_PORT:-8090}"
PID_FILE="$DIR/navi_bridge.pid"
LOG_FILE="$DIR/navi_bridge.log"
MAX_LOG_BYTES=$((5 * 1024 * 1024))

# Rotate log if > 5 MB
if [ -f "$LOG_FILE" ]; then
  SIZE=$(wc -c < "$LOG_FILE" 2>/dev/null || echo 0)
  if [ "$SIZE" -gt "$MAX_LOG_BYTES" ]; then
    mv -f "$LOG_FILE" "${LOG_FILE}.1"
  fi
fi

# Stop existing PID cleanly if running
if [ -f "$PID_FILE" ]; then
  OLD_PID="$(cat "$PID_FILE" || true)"
  if [ -n "$OLD_PID" ] && kill -0 "$OLD_PID" 2>/dev/null; then
    echo "Stopping previous NaviBridge (PID $OLD_PID)..."
    kill "$OLD_PID" || true
    sleep 1
  fi
  rm -f "$PID_FILE"
fi

nohup python3 -m uvicorn navi_bridge:app --host "$HOST" --port "$PORT" >>"$LOG_FILE" 2>&1 &
NEW_PID=$!
echo "$NEW_PID" > "$PID_FILE"
echo "Started NaviBridge v6.0 (PID $NEW_PID) on http://${HOST}:${PORT}"

# Wait for /health
for i in $(seq 1 20); do
  if curl -fsS "http://${HOST}:${PORT}/health" >/dev/null 2>&1; then
    echo "NaviBridge /health OK!"
    exit 0
  fi
  sleep 0.5
done

echo "Warning: /health did not respond within 10s. Check $LOG_FILE" >&2
exit 1
