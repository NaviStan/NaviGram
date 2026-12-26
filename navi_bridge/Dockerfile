FROM python:3.12-slim

WORKDIR /app
ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PORT=8090 \
    NAVI_DB_PATH=/app/data/navi_bridge.db \
    NAVI_BACKUP_DIR=/app/data/backups

COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY navi_bridge.py connectors_router.py scan_router.py hive_router.py config.example.json ./
RUN mkdir -p /app/data/backups

EXPOSE 8090
CMD ["sh", "-c", "uvicorn navi_bridge:app --host 0.0.0.0 --port ${PORT:-8090}"]
