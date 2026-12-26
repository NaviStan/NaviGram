"""Connectors router for NaviBridge v6.0: ingest, feed, and RSS ingestion."""

from __future__ import annotations

import hashlib
import re
import time
import urllib.parse
import xml.etree.ElementTree as ET
from typing import Callable, Optional

from fastapi import APIRouter, Depends, HTTPException, Query
from pydantic import BaseModel, Field

BLOCKED_SCHEMES = {"javascript", "file", "intent", "data", "vbscript", "content", "about", "blob"}
TRACKING_EXACT = {"fbclid", "gclid", "yclid", "si", "igsh", "igshid"}
RETENTION_SECONDS = 30 * 24 * 3600
URL_RE = re.compile(r"(?i)(?:https?|javascript|file|intent|data|vbscript)://[^\s<>\"')]+|(?:javascript|file|intent|data|vbscript):[^\s<>\"')]+")
FTS_TOKEN_RE = re.compile(r"[\w]+", re.UNICODE)
FTS_STOP = {"and", "or", "not", "near"}


def sanitize_url(raw_url: str) -> Optional[str]:
    if not raw_url:
        return None
    s = raw_url.strip()
    if not s or any(ord(c) <= 0x20 or ord(c) == 0x7F for c in s):
        return None
    if ":" not in s:
        return None
    scheme_prefix = s.split(":", 1)[0].strip().lower()
    if scheme_prefix in BLOCKED_SCHEMES or scheme_prefix not in ("http", "https"):
        return None
    parsed = urllib.parse.urlsplit(s)
    if parsed.scheme.lower() not in ("http", "https") or not parsed.netloc:
        return None
    q_items = urllib.parse.parse_qsl(parsed.query, keep_blank_values=False)
    filtered = []
    for k, v in q_items:
        kl = k.strip().lower()
        if kl.startswith("utm_") or kl.startswith("ref") or kl in TRACKING_EXACT:
            continue
        filtered.append((k, v))
    clean_query = urllib.parse.urlencode(filtered, doseq=True)
    return urllib.parse.urlunsplit((parsed.scheme.lower(), parsed.netloc, parsed.path, clean_query, parsed.fragment))


def classify_source(url: str, fallback: str = "web") -> str:
    if not url:
        return (fallback or "other").strip().lower()
    parsed = urllib.parse.urlsplit(url)
    host = (parsed.hostname or "").lower()
    path = (parsed.path or "").lower()
    if host in ("tiktok.com", "vm.tiktok.com", "vt.tiktok.com") or host.endswith(".tiktok.com"):
        return "tiktok"
    if host in ("youtube.com", "youtu.be") or host.endswith(".youtube.com"):
        return "youtube"
    if host in ("t.me", "telegram.me", "telegram.dog") or host.endswith(".telegram.org"):
        return "telegram"
    if host in ("wa.me", "whatsapp.com") or host.endswith(".whatsapp.com"):
        return "whatsapp"
    if path.endswith((".rss", ".atom", ".xml")) or "/feed" in path or "/rss" in path:
        return "rss"
    fb = (fallback or "web").strip().lower()
    return fb if fb in ("tiktok", "youtube", "telegram", "whatsapp", "rss", "web", "other") else "web"


def safe_fts_query(raw: str) -> str:
    tokens = []
    for tok in FTS_TOKEN_RE.findall(raw or ""):
        if tok.lower() in FTS_STOP:
            continue
        esc = tok.replace('"', '""')
        tokens.append(f'"{esc}"*')
        if len(tokens) >= 12:
            break
    return " ".join(tokens)


def event_hash(source: str, external_id: str, author: str, title: str, text: str, url: str) -> str:
    raw = "|".join([
        (source or "").strip().lower(),
        (external_id or "").strip(),
        (author or "").strip(),
        (title or "").strip(),
        (text or "").strip(),
        (url or "").strip(),
    ])
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()


def make_card(title: str, summary: str, badges: list[str], actions: list[dict] | None = None, data: dict | None = None, ok: bool = True) -> dict:
    return {
        "ok": ok,
        "schema": "1",
        "card": {
            "title": title,
            "summary": summary,
            "badges": badges,
            "actions": actions or [],
        },
        "data": data or {},
    }


class ConnectorIngestRequest(BaseModel):
    source: str = "web"
    external_id: str = ""
    author: str = ""
    title: str = ""
    text: str = ""
    url: str = ""
    timestamp: Optional[int] = None
    content_hash: Optional[str] = None


class RssIngestRequest(BaseModel):
    feed_url: str = ""
    xml_content: str = Field(..., max_length=512_000)


def create_connectors_router(get_conn: Callable, auth_dep, shield_fn: Callable[[str], str]) -> APIRouter:
    router = APIRouter(prefix="/connectors", tags=["connectors"], dependencies=[Depends(auth_dep)])

    def _cleanup_old(conn) -> int:
        cutoff = int(time.time()) - RETENTION_SECONDS
        cur = conn.execute("DELETE FROM events_stream WHERE ts < ?", (cutoff,))
        return cur.rowcount

    @router.post("/ingest")
    def ingest_event(req: ConnectorIngestRequest):
        clean_url = ""
        if req.url:
            san = sanitize_url(req.url)
            if san is None:
                raise HTTPException(status_code=400, detail="Blocked or invalid URL scheme")
            clean_url = san
        elif req.text:
            m = URL_RE.search(req.text)
            if m:
                san = sanitize_url(m.group(0))
                if san:
                    clean_url = san

        source = classify_source(clean_url, req.source)
        safe_title = shield_fn(req.title or "")
        safe_text = shield_fn(req.text or "")
        safe_author = shield_fn(req.author or "")
        ts = int(req.timestamp or time.time())
        if ts > 10_000_000_000:
            ts = ts // 1000
        digest = (req.content_hash or "").strip() or event_hash(source, req.external_id, safe_author, safe_title, safe_text, clean_url)

        with get_conn() as conn:
            pruned = _cleanup_old(conn)
            cur = conn.execute(
                "INSERT OR IGNORE INTO events_stream(source, external_id, author, title, text, url, content_hash, ts) "
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                (source, req.external_id, safe_author, safe_title, safe_text, clean_url, digest, ts),
            )
            inserted = cur.rowcount > 0
            conn.commit()

        return make_card(
            title="Connector Event Saved" if inserted else "Duplicate Event Skipped",
            summary=f"Source: {source} | hash: {digest[:12]}…",
            badges=[source.upper(), "NEW" if inserted else "DEDUP"],
            actions=[{"label": "View Feed", "type": "command", "payload": "/events"}],
            data={"inserted": inserted, "source": source, "url": clean_url, "content_hash": digest, "pruned": pruned},
        )

    @router.get("/feed")
    def get_feed(
        source: str = Query("all"),
        q: str = Query(""),
        limit: int = Query(30, ge=1, le=200),
    ):
        src = (source or "all").strip().lower()
        filter_src = src not in ("", "all")
        fts = safe_fts_query(q)
        with get_conn() as conn:
            _cleanup_old(conn)
            if fts:
                if filter_src:
                    rows = conn.execute(
                        "SELECT e.id, e.source, e.external_id, e.author, e.title, e.text, e.url, e.content_hash, e.ts "
                        "FROM events_stream e JOIN events_stream_fts f ON e.id = f.rowid "
                        "WHERE events_stream_fts MATCH ? AND e.source = ? ORDER BY e.ts DESC LIMIT ?",
                        (fts, src, limit),
                    ).fetchall()
                else:
                    rows = conn.execute(
                        "SELECT e.id, e.source, e.external_id, e.author, e.title, e.text, e.url, e.content_hash, e.ts "
                        "FROM events_stream e JOIN events_stream_fts f ON e.id = f.rowid "
                        "WHERE events_stream_fts MATCH ? ORDER BY e.ts DESC LIMIT ?",
                        (fts, limit),
                    ).fetchall()
            elif filter_src:
                rows = conn.execute(
                    "SELECT id, source, external_id, author, title, text, url, content_hash, ts "
                    "FROM events_stream WHERE source = ? ORDER BY ts DESC LIMIT ?",
                    (src, limit),
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT id, source, external_id, author, title, text, url, content_hash, ts "
                    "FROM events_stream ORDER BY ts DESC LIMIT ?",
                    (limit,),
                ).fetchall()

        events = [
            {
                "id": r[0],
                "source": r[1],
                "external_id": r[2],
                "author": r[3],
                "title": r[4],
                "text": r[5],
                "url": r[6],
                "content_hash": r[7],
                "ts": r[8],
            }
            for r in rows
        ]
        summary = "\n".join(f"[{e['source']}] {e['title'] or e['text'][:60]}" for e in events[:5]) or "No matching events."
        return make_card(
            title=f"Unified Feed ({len(events)})",
            summary=summary,
            badges=[src.upper(), f"{len(events)} ITEMS"],
            actions=[{"label": "Sync", "type": "command", "payload": "/sync"}],
            data={"events": events},
        )

    @router.post("/rss")
    def ingest_rss(req: RssIngestRequest):
        if "<!DOCTYPE" in req.xml_content.upper() or "<!ENTITY" in req.xml_content.upper():
            raise HTTPException(status_code=400, detail="XML DTD/ENTITY declarations are forbidden")
        try:
            root = ET.fromstring(req.xml_content)
        except ET.ParseError as exc:
            raise HTTPException(status_code=400, detail=f"Invalid RSS/Atom XML: {exc}")

        inserted = 0
        deduped = 0
        items = root.findall(".//item") or root.findall(".//{http://www.w3.org/2005/Atom}entry")
        with get_conn() as conn:
            _cleanup_old(conn)
            for item in items[:100]:
                title = (item.findtext("title") or item.findtext("{http://www.w3.org/2005/Atom}title") or "").strip()
                link = (item.findtext("link") or "").strip()
                if not link:
                    link_el = item.find("{http://www.w3.org/2005/Atom}link")
                    if link_el is not None:
                        link = (link_el.attrib.get("href") or "").strip()
                desc = (
                    item.findtext("description")
                    or item.findtext("{http://www.w3.org/2005/Atom}summary")
                    or ""
                ).strip()
                clean_link = sanitize_url(link) or ""
                src = classify_source(clean_link, "rss") if clean_link else "rss"
                if src == "web":
                    src = "rss"
                safe_title = shield_fn(title)
                safe_desc = shield_fn(desc)
                digest = event_hash(src, clean_link or safe_title, req.feed_url, safe_title, safe_desc, clean_link)
                cur = conn.execute(
                    "INSERT OR IGNORE INTO events_stream(source, external_id, author, title, text, url, content_hash, ts) "
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    (src, clean_link or safe_title, shield_fn(req.feed_url), safe_title, safe_desc, clean_link, digest, int(time.time())),
                )
                if cur.rowcount > 0:
                    inserted += 1
                else:
                    deduped += 1
            conn.commit()

        return make_card(
            title="RSS Feed Ingested",
            summary=f"Inserted: {inserted} | Deduplicated: {deduped}",
            badges=["RSS", f"+{inserted}"],
            data={"inserted": inserted, "deduped": deduped},
        )

    return router
