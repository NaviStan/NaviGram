#!/usr/bin/env python3
"""NaviBridge v6.0 — FastAPI server bridge for NaviGram (Termux / Linux / Docker / Cloud Run)."""

from __future__ import annotations

import argparse
import hashlib
import hmac
import json
import os
import re
import shutil
import sqlite3
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
from contextlib import contextmanager
from pathlib import Path
from typing import Optional

THIS_DIR = Path(__file__).resolve().parent
if str(THIS_DIR) not in sys.path:
    sys.path.insert(0, str(THIS_DIR))

from fastapi import Depends, FastAPI, Header, HTTPException, Query
from pydantic import BaseModel, Field

from connectors_router import create_connectors_router, make_card, safe_fts_query
from hive_router import create_hive_router, init_hive_schema
from scan_router import create_scan_router, init_scan_schema

# Navi Shield (stack_guard) patterns
_NAVI_TOKEN_RE = re.compile(r'(?i)("?(?:x-navi-token|navi_token)"?\s*[:=]\s*"?)([^"\s,;}\r\n]+)("?)')
_GOOG_KEY_RE = re.compile(r'(?i)("?x-goog-api-key"?\s*[:=]\s*"?)([^"\s,;}\r\n]+)("?)')
_BEARER_RE = re.compile(r"(?i)(Bearer\s+)([A-Za-z0-9._~+/=-]{8,})")
_GEMINI_RE = re.compile(r"\bAIza[0-9A-Za-z_-]{20,}\b")
_SK_RE = re.compile(r"\bsk-(?:or-v1-)?[A-Za-z0-9_-]{16,}\b")
_TG_TOKEN_RE = re.compile(r"\b\d{6,12}:[A-Za-z0-9_-]{30,}\b")
_EMAIL_RE = re.compile(r"\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b")
_PRIVATE_IP_RE = re.compile(
    r"(?<!\d)(10\.\d{1,3}\.\d{1,3}\.\d{1,3}|192\.168\.\d{1,3}\.\d{1,3}|"
    r"172\.(?:1[6-9]|2\d|3[0-1])\.\d{1,3}\.\d{1,3}|"
    r"100\.(?:6[4-9]|[7-9]\d|1[0-1]\d|12[0-7])\.\d{1,3}\.\d{1,3})(?!\d)"
)
_PHONE_RE = re.compile(r"(?<!\d)(\+?\d[\d\s().-]{8,16}\d)(?!\d)")


def stack_guard(text: str) -> str:
    """Navi Shield redactor masking PII, API keys, tokens, and private IPs."""
    if not text:
        return ""
    out = text
    out = _NAVI_TOKEN_RE.sub(r"\1[REDACTED_NAVI_TOKEN]\3", out)
    out = _GOOG_KEY_RE.sub(r"\1[REDACTED_KEY]\3", out)
    out = _BEARER_RE.sub(r"\1[REDACTED_KEY]", out)
    out = _GEMINI_RE.sub("[REDACTED_KEY]", out)
    out = _SK_RE.sub("[REDACTED_KEY]", out)
    out = _TG_TOKEN_RE.sub("[REDACTED_TG_TOKEN]", out)
    out = _EMAIL_RE.sub("[REDACTED_EMAIL]", out)
    out = _PRIVATE_IP_RE.sub("[REDACTED_PRIVATE_IP]", out)

    def _mask_phone(match: re.Match) -> str:
        cand = match.group(1)
        digits = sum(1 for c in cand if c.isdigit())
        cue = cand.startswith("+") or "-" in cand or " " in cand or "(" in cand
        if 10 <= digits <= 15 and (cue or digits in (11, 12)):
            return "[REDACTED_PHONE]"
        return cand

    return _PHONE_RE.sub(_mask_phone, out)


def load_runtime_config(config_path: Optional[str] = None) -> dict:
    cfg = {
        "db_path": os.environ.get("NAVI_DB_PATH", str(THIS_DIR / "data" / "navi_bridge.db")),
        "backup_dir": os.environ.get("NAVI_BACKUP_DIR", str(THIS_DIR / "data" / "backups")),
        "navi_token": os.environ.get("NAVI_BRIDGE_TOKEN", ""),
        "primary_ollama_url": os.environ.get("PRIMARY_OLLAMA_URL", ""),
        "local_ollama_url": os.environ.get("LOCAL_OLLAMA_URL", ""),
        "ollama_model": os.environ.get("OLLAMA_MODEL", "llama3"),
        "gemini_api_key": os.environ.get("GEMINI_API_KEY", ""),
        "gemini_model": os.environ.get("GEMINI_MODEL", "gemini-3.5-flash-lite"),
        "openrouter_api_key": os.environ.get("OPENROUTER_API_KEY", ""),
        "openrouter_model": os.environ.get("OPENROUTER_MODEL", "openrouter/auto"),
        "health_cache_ttl": int(os.environ.get("HEALTH_CACHE_TTL", "60")),
    }
    path = Path(config_path) if config_path else (THIS_DIR / "config.json")
    if path.is_file():
        file_cfg = json.loads(path.read_text(encoding="utf-8"))
        for k, v in file_cfg.items():
            if k in cfg and not os.environ.get(k.upper()):
                cfg[k] = v
    return cfg


def init_core_schema(conn: sqlite3.Connection) -> None:
    conn.execute("PRAGMA journal_mode=WAL;")
    conn.execute("PRAGMA synchronous=NORMAL;")
    conn.execute("PRAGMA busy_timeout=5000;")

    conn.execute(
        "CREATE TABLE IF NOT EXISTS knowledge_vault("
        "id INTEGER PRIMARY KEY AUTOINCREMENT, "
        "content TEXT NOT NULL, "
        "tag TEXT NOT NULL DEFAULT 'note', "
        "source TEXT NOT NULL DEFAULT 'navigram', "
        "content_hash TEXT NOT NULL UNIQUE, "
        "ts INTEGER NOT NULL)"
    )
    conn.execute(
        "CREATE VIRTUAL TABLE IF NOT EXISTS knowledge_vault_fts USING fts5("
        "content, tag, source, content='knowledge_vault', content_rowid='id')"
    )
    conn.execute(
        "CREATE TRIGGER IF NOT EXISTS knowledge_vault_ai AFTER INSERT ON knowledge_vault BEGIN "
        "INSERT INTO knowledge_vault_fts(rowid, content, tag, source) VALUES(new.id, new.content, new.tag, new.source); "
        "END"
    )
    conn.execute(
        "CREATE TRIGGER IF NOT EXISTS knowledge_vault_ad AFTER DELETE ON knowledge_vault BEGIN "
        "INSERT INTO knowledge_vault_fts(knowledge_vault_fts, rowid, content, tag, source) "
        "VALUES('delete', old.id, old.content, old.tag, old.source); "
        "END"
    )
    conn.execute(
        "CREATE TRIGGER IF NOT EXISTS knowledge_vault_au AFTER UPDATE ON knowledge_vault BEGIN "
        "INSERT INTO knowledge_vault_fts(knowledge_vault_fts, rowid, content, tag, source) "
        "VALUES('delete', old.id, old.content, old.tag, old.source); "
        "INSERT INTO knowledge_vault_fts(rowid, content, tag, source) VALUES(new.id, new.content, new.tag, new.source); "
        "END"
    )

    conn.execute(
        "CREATE TABLE IF NOT EXISTS events_stream("
        "id INTEGER PRIMARY KEY AUTOINCREMENT, "
        "source TEXT NOT NULL, "
        "external_id TEXT NOT NULL DEFAULT '', "
        "author TEXT NOT NULL DEFAULT '', "
        "title TEXT NOT NULL DEFAULT '', "
        "text TEXT NOT NULL DEFAULT '', "
        "url TEXT NOT NULL DEFAULT '', "
        "content_hash TEXT NOT NULL UNIQUE, "
        "ts INTEGER NOT NULL)"
    )
    conn.execute(
        "CREATE VIRTUAL TABLE IF NOT EXISTS events_stream_fts USING fts5("
        "source, author, title, text, url, content='events_stream', content_rowid='id')"
    )
    conn.execute(
        "CREATE TRIGGER IF NOT EXISTS events_stream_ai AFTER INSERT ON events_stream BEGIN "
        "INSERT INTO events_stream_fts(rowid, source, author, title, text, url) "
        "VALUES(new.id, new.source, new.author, new.title, new.text, new.url); "
        "END"
    )
    conn.execute(
        "CREATE TRIGGER IF NOT EXISTS events_stream_ad AFTER DELETE ON events_stream BEGIN "
        "INSERT INTO events_stream_fts(events_stream_fts, rowid, source, author, title, text, url) "
        "VALUES('delete', old.id, old.source, old.author, old.title, old.text, old.url); "
        "END"
    )
    conn.execute(
        "CREATE TRIGGER IF NOT EXISTS events_stream_au AFTER UPDATE ON events_stream BEGIN "
        "INSERT INTO events_stream_fts(events_stream_fts, rowid, source, author, title, text, url) "
        "VALUES('delete', old.id, old.source, old.author, old.title, old.text, old.url); "
        "INSERT INTO events_stream_fts(rowid, source, author, title, text, url) "
        "VALUES(new.id, new.source, new.author, new.title, new.text, new.url); "
        "END"
    )
    init_scan_schema(conn)
    init_hive_schema(conn)
    conn.commit()


class AiCascade:
    """Cached cascade: PRIMARY_OLLAMA_URL -> LOCAL_OLLAMA_URL -> GEMINI -> OPENROUTER -> offline FTS5."""

    def __init__(self, cfg: dict, get_conn):
        self.cfg = cfg
        self.get_conn = get_conn
        self._health_cache: dict = {}
        self._health_ts: float = 0.0
        self._lock = threading.Lock()

    def _probe_http(self, url: str, timeout: float = 1.5) -> bool:
        if not url:
            return False
        try:
            req = urllib.request.Request(url, method="GET")
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                return 200 <= resp.status < 500
        except Exception:
            return False

    def get_health(self, refresh: bool = False) -> dict:
        ttl = max(5, int(self.cfg.get("health_cache_ttl", 60)))
        now = time.monotonic()
        with self._lock:
            if not refresh and self._health_cache and (now - self._health_ts) < ttl:
                return dict(self._health_cache)
            primary_url = self.cfg.get("primary_ollama_url", "")
            local_url = self.cfg.get("local_ollama_url", "")
            status = {
                "bridge": "online",
                "primary": "online" if self._probe_http(primary_url) else ("off" if not primary_url else "unreachable"),
                "local": "online" if self._probe_http(local_url) else ("off" if not local_url else "unreachable"),
                "gemini": "configured" if self.cfg.get("gemini_api_key") else "off",
                "openrouter": "configured" if self.cfg.get("openrouter_api_key") else "off",
                "offline_fts5": "ready",
            }
            self._health_cache = status
            self._health_ts = now
            return dict(status)

    def _call_ollama(self, base_url: str, prompt: str, system_prompt: str) -> str:
        url = base_url.rstrip("/") + "/api/generate"
        body = json.dumps({
            "model": self.cfg.get("ollama_model", "llama3"),
            "prompt": prompt,
            "system": system_prompt,
            "stream": False,
        }).encode("utf-8")
        req = urllib.request.Request(url, data=body, headers={"Content-Type": "application/json"}, method="POST")
        with urllib.request.urlopen(req, timeout=15) as resp:
            data = json.loads(resp.read().decode("utf-8"))
            return (data.get("response") or "").strip()

    def _call_gemini(self, prompt: str, system_prompt: str) -> str:
        api_key = self.cfg.get("gemini_api_key", "")
        model = self.cfg.get("gemini_model", "gemini-3.5-flash-lite")
        url = f"https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent"
        full_prompt = f"{system_prompt}\n\n{prompt}".strip() if system_prompt else prompt
        body = json.dumps({
            "contents": [{"parts": [{"text": full_prompt}]}],
        }).encode("utf-8")
        req = urllib.request.Request(
            url,
            data=body,
            headers={
                "Content-Type": "application/json",
                "x-goog-api-key": api_key,
            },
            method="POST",
        )
        with urllib.request.urlopen(req, timeout=20) as resp:
            data = json.loads(resp.read().decode("utf-8"))
            cands = data.get("candidates") or []
            if cands:
                parts = ((cands[0].get("content") or {}).get("parts")) or []
                text = "".join(p.get("text", "") for p in parts).strip()
                if text:
                    return text
        raise RuntimeError("Empty Gemini response")

    def _call_openrouter(self, prompt: str, system_prompt: str) -> str:
        api_key = self.cfg.get("openrouter_api_key", "")
        messages = []
        if system_prompt:
            messages.append({"role": "system", "content": system_prompt})
        messages.append({"role": "user", "content": prompt})
        body = json.dumps({
            "model": self.cfg.get("openrouter_model", "openrouter/auto"),
            "messages": messages,
        }).encode("utf-8")
        req = urllib.request.Request(
            "https://openrouter.ai/api/v1/chat/completions",
            data=body,
            headers={
                "Content-Type": "application/json",
                "Authorization": f"Bearer {api_key}",
                "X-Title": "NaviBridge-v6",
            },
            method="POST",
        )
        with urllib.request.urlopen(req, timeout=20) as resp:
            data = json.loads(resp.read().decode("utf-8"))
            choices = data.get("choices") or []
            if choices:
                txt = ((choices[0].get("message") or {}).get("content") or "").strip()
                if txt:
                    return txt
        raise RuntimeError("Empty OpenRouter response")

    def _offline_fts_reply(self, query: str) -> str:
        fts = safe_fts_query(query)
        snippets = []
        if fts:
            with self.get_conn() as conn:
                rows = conn.execute(
                    "SELECT k.tag, k.content FROM knowledge_vault k JOIN knowledge_vault_fts f ON k.id = f.rowid "
                    "WHERE knowledge_vault_fts MATCH ? ORDER BY k.ts DESC LIMIT 3",
                    (fts,),
                ).fetchall()
                snippets.extend(f"[{r[0]}] {r[1][:180]}" for r in rows)
                ev_rows = conn.execute(
                    "SELECT e.source, e.title, e.text FROM events_stream e JOIN events_stream_fts f ON e.id = f.rowid "
                    "WHERE events_stream_fts MATCH ? ORDER BY e.ts DESC LIMIT 3",
                    (fts,),
                ).fetchall()
                snippets.extend(f"[{r[0]}] {(r[1] + ' — ') if r[1] else ''}{r[2][:160]}" for r in ev_rows)
        if snippets:
            return "Offline FTS5 matches:\n" + "\n".join(snippets)
        return "Offline FTS5 fallback active: no local memory matched this query."

    def generate(self, message: str, system_prompt: str = "", use_memory: bool = True) -> tuple[str, str]:
        safe_msg = stack_guard(message)
        mem_ctx = ""
        if use_memory:
            fts = safe_fts_query(safe_msg)
            if fts:
                with self.get_conn() as conn:
                    rows = conn.execute(
                        "SELECT k.content FROM knowledge_vault k JOIN knowledge_vault_fts f ON k.id = f.rowid "
                        "WHERE knowledge_vault_fts MATCH ? ORDER BY k.ts DESC LIMIT 3",
                        (fts,),
                    ).fetchall()
                    if rows:
                        mem_ctx = "\nMemory:\n" + "\n".join(f"- {r[0][:200]}" for r in rows)
        prompt = safe_msg + mem_ctx

        health = self.get_health(refresh=False)
        attempts = [
            ("primary_ollama", lambda: self._call_ollama(self.cfg["primary_ollama_url"], prompt, system_prompt),
             bool(self.cfg.get("primary_ollama_url")) and health.get("primary") == "online"),
            ("local_ollama", lambda: self._call_ollama(self.cfg["local_ollama_url"], prompt, system_prompt),
             bool(self.cfg.get("local_ollama_url")) and health.get("local") == "online"),
            ("gemini", lambda: self._call_gemini(prompt, system_prompt), bool(self.cfg.get("gemini_api_key"))),
            ("openrouter", lambda: self._call_openrouter(prompt, system_prompt), bool(self.cfg.get("openrouter_api_key"))),
        ]
        for provider_name, fn, enabled in attempts:
            if not enabled:
                continue
            try:
                reply = fn()
                if reply:
                    return stack_guard(reply), provider_name
            except Exception:
                continue
        return stack_guard(self._offline_fts_reply(safe_msg)), "offline_fts5"


class RememberRequest(BaseModel):
    content: str = Field(..., min_length=1, max_length=20_000)
    tag: str = "note"
    source: str = "navigram"


class ChatRequest(BaseModel):
    message: str = Field(..., min_length=1, max_length=20_000)
    system_prompt: str = ""
    use_memory: bool = True


class AgentRunRequest(BaseModel):
    goal: str = Field(..., min_length=1, max_length=10_000)


class CommandRequest(BaseModel):
    command: str = Field(..., min_length=1, max_length=4_000)


def create_app(db_path: Optional[str] = None, config_override: Optional[dict] = None) -> FastAPI:
    cfg = load_runtime_config()
    if config_override:
        cfg.update(config_override)
    if db_path:
        cfg["db_path"] = db_path
    db_file = Path(cfg["db_path"])
    db_file.parent.mkdir(parents=True, exist_ok=True)
    backup_dir = Path(cfg["backup_dir"])
    backup_dir.mkdir(parents=True, exist_ok=True)

    @contextmanager
    def get_conn():
        conn = sqlite3.connect(str(db_file), timeout=5.0, check_same_thread=False)
        conn.execute("PRAGMA journal_mode=WAL;")
        conn.execute("PRAGMA synchronous=NORMAL;")
        conn.execute("PRAGMA busy_timeout=5000;")
        try:
            yield conn
        finally:
            conn.close()

    with get_conn() as init_c:
        init_core_schema(init_c)

    cascade = AiCascade(cfg, get_conn)

    def verify_token(x_navi_token: Optional[str] = Header(default=None, alias="X-NAVI-Token")):
        expected = (cfg.get("navi_token") or "").strip()
        if not expected:
            return True
        provided = (x_navi_token or "").strip()
        if not provided or not hmac.compare_digest(provided, expected):
            raise HTTPException(status_code=401, detail="Invalid or missing X-NAVI-Token")
        return True

    app = FastAPI(title="NaviBridge v6.0", version="6.0.0")

    @app.get("/health")
    def health(refresh: bool = Query(False)):
        status = cascade.get_health(refresh=refresh)
        with get_conn() as conn:
            status["vault_count"] = conn.execute("SELECT COUNT(*) FROM knowledge_vault").fetchone()[0]
            status["events_count"] = conn.execute("SELECT COUNT(*) FROM events_stream").fetchone()[0]
        return make_card(
            title="NaviBridge v6.0 Healthy",
            summary=f"Primary: {status['primary']} | Local: {status['local']} | Gemini: {status['gemini']} | Vault: {status['vault_count']}",
            badges=["BRIDGE v6.0", "WAL+FTS5", "SHIELD ON"],
            actions=[
                {"label": "Status", "type": "command", "payload": "/status"},
                {"label": "Backup", "type": "command", "payload": "/backup"},
            ],
            data=status,
        )

    @app.post("/core/remember", dependencies=[Depends(verify_token)])
    def core_remember(req: RememberRequest):
        safe_content = stack_guard(req.content.strip())
        safe_tag = stack_guard((req.tag or "note").strip())
        digest = hashlib.sha256(f"{safe_tag}|{safe_content}".encode("utf-8")).hexdigest()
        with get_conn() as conn:
            cur = conn.execute(
                "INSERT OR IGNORE INTO knowledge_vault(content, tag, source, content_hash, ts) VALUES(?, ?, ?, ?, ?)",
                (safe_content, safe_tag, req.source, digest, int(time.time())),
            )
            inserted = cur.rowcount > 0
            conn.commit()
        return make_card(
            title="Remembered in NAVI" if inserted else "Already in Vault",
            summary=safe_content[:200],
            badges=[safe_tag.upper(), "NEW" if inserted else "DEDUP"],
            actions=[{"label": "Query Vault", "type": "command", "payload": f"/find {safe_content.split()[0]}"}],
            data={"inserted": inserted, "content_hash": digest},
        )

    @app.get("/core/query", dependencies=[Depends(verify_token)])
    def core_query(q: str = Query(""), limit: int = Query(10, ge=1, le=100)):
        fts = safe_fts_query(q)
        with get_conn() as conn:
            if fts:
                rows = conn.execute(
                    "SELECT k.id, k.content, k.tag, k.source, k.ts FROM knowledge_vault k "
                    "JOIN knowledge_vault_fts f ON k.id = f.rowid "
                    "WHERE knowledge_vault_fts MATCH ? ORDER BY k.ts DESC LIMIT ?",
                    (fts, limit),
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT id, content, tag, source, ts FROM knowledge_vault ORDER BY ts DESC LIMIT ?",
                    (limit,),
                ).fetchall()
        items = [{"id": r[0], "content": r[1], "tag": r[2], "source": r[3], "ts": r[4]} for r in rows]
        summary = "\n".join(f"[{i['tag']}] {i['content'][:90]}" for i in items[:5]) or "No matches in vault."
        return make_card(
            title=f"Vault Query ({len(items)})",
            summary=summary,
            badges=["FTS5", f"{len(items)}"],
            data={"items": items},
        )

    @app.get("/core/events", dependencies=[Depends(verify_token)])
    def core_events(limit: int = Query(30, ge=1, le=200)):
        with get_conn() as conn:
            rows = conn.execute(
                "SELECT id, source, external_id, author, title, text, url, content_hash, ts "
                "FROM events_stream ORDER BY ts DESC LIMIT ?",
                (limit,),
            ).fetchall()
        events = [
            {"id": r[0], "source": r[1], "external_id": r[2], "author": r[3], "title": r[4], "text": r[5], "url": r[6], "content_hash": r[7], "ts": r[8]}
            for r in rows
        ]
        summary = "\n".join(f"[{e['source']}] {e['title'] or e['text'][:60]}" for e in events[:5]) or "No events yet."
        return make_card(
            title=f"Events Stream ({len(events)})",
            summary=summary,
            badges=["EVENTS", f"{len(events)}"],
            data={"events": events},
        )

    @app.post("/core/backup", dependencies=[Depends(verify_token)])
    def core_backup():
        target = backup_dir / f"navi_bridge_{int(time.time())}.db"
        with get_conn() as conn:
            escaped = str(target).replace("'", "''")
            conn.execute(f"VACUUM INTO '{escaped}'")
        digest = hashlib.sha256(target.read_bytes()).hexdigest()
        return make_card(
            title="Bridge DB Backup Created",
            summary=f"File: {target.name}\nSHA-256: {digest[:16]}…",
            badges=["BACKUP", "SHA-256"],
            actions=[{"label": "Copy SHA-256", "type": "copy", "payload": digest}],
            data={"file": target.name, "sha256": digest, "bytes": target.stat().st_size},
        )

    @app.post("/ai/chat", dependencies=[Depends(verify_token)])
    def ai_chat(req: ChatRequest):
        reply, provider = cascade.generate(req.message, req.system_prompt, req.use_memory)
        return make_card(
            title=f"NAVI ({provider})",
            summary=reply,
            badges=[provider.upper(), "SHIELD ON"],
            actions=[
                {"label": "Draft", "type": "draft", "payload": reply},
                {"label": "Copy", "type": "copy", "payload": reply},
            ],
            data={"reply": reply, "provider": provider},
        )

    @app.post("/agent/run", dependencies=[Depends(verify_token)])
    def agent_run(req: AgentRunRequest):
        safe_goal = stack_guard(req.goal)
        reply, provider = cascade.generate(
            f"Analyze this goal and return concise steps:\n{safe_goal}",
            "You are NAVI Agent v6.0.",
            use_memory=True,
        )
        return make_card(
            title="NAVI Agent Result",
            summary=reply,
            badges=["AGENT", provider.upper()],
            actions=[
                {"label": "Copy", "type": "copy", "payload": reply},
                {"label": "Status", "type": "command", "payload": "/status"},
            ],
            data={"goal": safe_goal, "reply": reply, "provider": provider},
        )

    @app.post("/command", dependencies=[Depends(verify_token)])
    def run_command(req: CommandRequest):
        cmd = req.command.strip()
        low = cmd.lower()
        if low == "/status":
            return health(refresh=False)
        if low.startswith("/find "):
            return core_query(q=cmd[6:].strip(), limit=10)
        if low.startswith("/remember "):
            return core_remember(RememberRequest(content=cmd[10:].strip(), tag="cmd", source="navigram"))
        if low == "/backup":
            return core_backup()
        if low == "/events":
            return core_events(limit=15)
        reply, provider = cascade.generate(cmd, "Respond briefly to this NAVI command.", use_memory=True)
        return make_card(
            title=f"Command ({provider})",
            summary=reply,
            badges=["COMMAND", provider.upper()],
            data={"reply": reply, "provider": provider},
        )

    app.include_router(create_connectors_router(get_conn, verify_token, stack_guard))
    app.include_router(create_scan_router(get_conn, verify_token, stack_guard))
    app.include_router(create_hive_router(get_conn, verify_token, stack_guard))
    return app


app = create_app()


def _run_selftest() -> int:
    """Zero-external-test-runner selftest against a temporary SQLite DB and live loopback uvicorn."""
    import socket
    import uvicorn

    with tempfile.TemporaryDirectory(prefix="navi_bridge_selftest_") as td:
        db_file = os.path.join(td, "test.db")
        bk_dir = os.path.join(td, "backups")
        token = "test-secret-token-123"
        test_app = create_app(db_path=db_file, config_override={"backup_dir": bk_dir, "navi_token": token})

        openapi_paths = set(test_app.openapi().get("paths", {}).keys())
        required = {
            "/health", "/core/remember", "/core/query", "/core/events", "/core/backup",
            "/ai/chat", "/agent/run", "/command",
            "/connectors/ingest", "/connectors/feed", "/connectors/rss",
            "/scan/rules", "/scan/ingest", "/scan/hits", "/scan/search", "/scan/entity", "/scan/profile/{user_id}",
            "/hive/task", "/hive/tasks", "/dominator/manifest", "/recon/ping",
        }
        missing = required - openapi_paths
        assert not missing, f"Missing routes: {missing}"

        masked = stack_guard("X-NAVI-Token: supersecret Bearer abcdefgh123456 email a@b.co phone +380501234567 ip 192.168.1.55")
        assert "supersecret" not in masked and "abcdefgh123456" not in masked and "a@b.co" not in masked and "192.168.1.55" not in masked
        assert "127.0.0.1" in stack_guard("local 127.0.0.1 ok")

        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
            sock.bind(("127.0.0.1", 0))
            port = sock.getsockname()[1]
        server = uvicorn.Server(uvicorn.Config(test_app, host="127.0.0.1", port=port, log_level="error"))
        th = threading.Thread(target=server.run, daemon=True)
        th.start()
        base = f"http://127.0.0.1:{port}"

        def _http(method: str, path: str, body: dict | None = None, use_auth: bool = True) -> tuple[int, dict]:
            raw = json.dumps(body).encode("utf-8") if body is not None else None
            hdrs = {"Accept": "application/json"}
            if body is not None:
                hdrs["Content-Type"] = "application/json"
            if use_auth:
                hdrs["X-NAVI-Token"] = token
            req = urllib.request.Request(base + path, data=raw, headers=hdrs, method=method)
            try:
                with urllib.request.urlopen(req, timeout=5) as resp:
                    return resp.status, json.loads(resp.read().decode("utf-8"))
            except urllib.error.HTTPError as exc:
                return exc.code, json.loads(exc.read().decode("utf-8"))

        try:
            for _ in range(40):
                try:
                    _http("GET", "/health", use_auth=False)
                    break
                except Exception:
                    time.sleep(0.05)

            assert _http("POST", "/core/remember", {"content": "unauth"}, use_auth=False)[0] == 401
            code, rem = _http("POST", "/core/remember", {"content": "alpha tactical signal", "tag": "ops"})
            assert code == 200 and rem["ok"] and rem["schema"] == "1" and rem["data"]["inserted"] is True
            _, qry = _http("GET", "/core/query?q=tactical&limit=10")
            assert len(qry["data"]["items"]) == 1
            _, chat = _http("POST", "/ai/chat", {"message": "tactical"})
            assert chat["data"]["provider"] == "offline_fts5"
            _, bk = _http("POST", "/core/backup", {})
            assert len(bk["data"]["sha256"]) == 64

            _, ing = _http("POST", "/connectors/ingest", {
                "source": "web", "url": "https://www.tiktok.com/@navi/video/123?utm_source=tg&si=abc&v=1", "title": "Clip", "text": "Watch"
            })
            assert ing["data"]["source"] == "tiktok" and "utm_source" not in ing["data"]["url"] and "si=" not in ing["data"]["url"]
            _, dup = _http("POST", "/connectors/ingest", {
                "source": "web", "url": "https://www.tiktok.com/@navi/video/123?v=1", "title": "Clip", "text": "Watch"
            })
            assert dup["data"]["inserted"] is False

            _, r_res = _http("POST", "/scan/rules", {"name": "Drone", "expression": '+drone -toy "night flight"'})
            assert r_res["data"]["id"] > 0
            _, s_res = _http("POST", "/scan/ingest", {
                "sender_id": "42", "username": "alpha1", "display_name": "Alpha",
                "text": "drone night flight ping @spotter test@example.org",
            })
            assert len(s_res["data"]["matched_rules"]) == 1 and "spotter" in s_res["data"]["entities"]["usernames"]

            _, man = _http("GET", "/dominator/manifest")
            assert len(man["data"]["state_sha256"]) == 64
        finally:
            server.should_exit = True
            th.join(timeout=3.0)

        print(f"SELFTEST OK — verified {len(required)} routes, auth, WAL+FTS5, Navi Shield, AI cascade, Connectors, NaviScan, Hive/Dominator")
    return 0


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="NaviBridge v6.0 Server")
    parser.add_argument("--selftest", action="store_true", help="Run self-test on temporary DB and exit")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8090)
    args = parser.parse_args()
    if args.selftest:
        raise SystemExit(_run_selftest())
    import uvicorn

    uvicorn.run("navi_bridge:app", host=args.host, port=args.port, reload=False)
