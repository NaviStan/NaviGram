"""NaviScan router: rule engine (+word -minus "phrase" / regex / sender_id),
entity extraction (@username / URL / email / phone), and profile change tracking."""

from __future__ import annotations

import re
import shlex
import time
from typing import Callable, Optional

from fastapi import APIRouter, Depends, HTTPException, Query
from pydantic import BaseModel

from connectors_router import make_card, safe_fts_query, sanitize_url

USERNAME_RE = re.compile(r"(?<![\w.])@([A-Za-z][A-Za-z0-9_]{3,31})\b")
URL_RE = re.compile(r"https?://[^\s<>\"')]+", re.IGNORECASE)
EMAIL_RE = re.compile(r"\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b")
PHONE_RE = re.compile(r"(?<!\d)(\+?\d[\d\s().-]{8,16}\d)(?!\d)")


def init_scan_schema(conn) -> None:
    conn.execute(
        "CREATE TABLE IF NOT EXISTS scan_rules("
        "id INTEGER PRIMARY KEY AUTOINCREMENT, "
        "name TEXT NOT NULL, "
        "expression TEXT NOT NULL DEFAULT '', "
        "is_regex INTEGER NOT NULL DEFAULT 0, "
        "sender_id TEXT NOT NULL DEFAULT '', "
        "enabled INTEGER NOT NULL DEFAULT 1, "
        "created_at INTEGER NOT NULL)"
    )
    conn.execute(
        "CREATE TABLE IF NOT EXISTS scan_hits("
        "id INTEGER PRIMARY KEY AUTOINCREMENT, "
        "rule_id INTEGER NOT NULL, "
        "rule_name TEXT NOT NULL, "
        "chat_id TEXT NOT NULL DEFAULT '', "
        "sender_id TEXT NOT NULL DEFAULT '', "
        "username TEXT NOT NULL DEFAULT '', "
        "text TEXT NOT NULL, "
        "entities_json TEXT NOT NULL DEFAULT '{}', "
        "ts INTEGER NOT NULL)"
    )
    conn.execute(
        "CREATE TABLE IF NOT EXISTS scan_profile_changes("
        "id INTEGER PRIMARY KEY AUTOINCREMENT, "
        "user_id TEXT NOT NULL, "
        "field TEXT NOT NULL, "
        "old_value TEXT NOT NULL DEFAULT '', "
        "new_value TEXT NOT NULL DEFAULT '', "
        "ts INTEGER NOT NULL)"
    )
    conn.execute(
        "CREATE VIRTUAL TABLE IF NOT EXISTS scan_hits_fts USING fts5("
        "rule_name, username, text, content='scan_hits', content_rowid='id')"
    )
    conn.execute(
        "CREATE TRIGGER IF NOT EXISTS scan_hits_ai AFTER INSERT ON scan_hits BEGIN "
        "INSERT INTO scan_hits_fts(rowid, rule_name, username, text) VALUES(new.id, new.rule_name, new.username, new.text); "
        "END"
    )
    conn.execute(
        "CREATE TRIGGER IF NOT EXISTS scan_hits_ad AFTER DELETE ON scan_hits BEGIN "
        "INSERT INTO scan_hits_fts(scan_hits_fts, rowid, rule_name, username, text) "
        "VALUES('delete', old.id, old.rule_name, old.username, old.text); "
        "END"
    )
    conn.commit()


def extract_entities(text: str) -> dict:
    s = text or ""
    usernames = sorted(set(USERNAME_RE.findall(s)))
    urls = sorted({u for u in (sanitize_url(x) for x in URL_RE.findall(s)) if u})
    emails = sorted(set(EMAIL_RE.findall(s)))
    phones = sorted({p.strip() for p in PHONE_RE.findall(s) if 10 <= sum(ch.isdigit() for ch in p) <= 15})
    return {
        "usernames": usernames,
        "urls": urls,
        "emails": emails,
        "phones": phones,
    }


def match_rule(expression: str, is_regex: bool, target_sender: str, text: str, sender_id: str) -> bool:
    if target_sender and str(sender_id).strip() != str(target_sender).strip():
        return False
    expr = (expression or "").strip()
    if not expr:
        return bool(target_sender)
    if is_regex:
        try:
            return re.search(expr, text or "", flags=re.IGNORECASE) is not None
        except re.error:
            return False

    lower_text = (text or "").lower()
    try:
        tokens = shlex.split(expr)
    except ValueError:
        tokens = expr.split()

    required = []
    excluded = []
    phrases = []
    for tok in tokens:
        if tok.startswith("-") and len(tok) > 1:
            excluded.append(tok[1:].lower())
        elif tok.startswith("+") and len(tok) > 1:
            required.append(tok[1:].lower())
        elif " " in tok:
            phrases.append(tok.lower())
        else:
            required.append(tok.lower())

    if any(ex in lower_text for ex in excluded):
        return False
    if any(req not in lower_text for req in required):
        return False
    if any(ph not in lower_text for ph in phrases):
        return False
    return True


class ScanRuleCreate(BaseModel):
    name: str
    expression: str = ""
    is_regex: bool = False
    sender_id: str = ""
    enabled: bool = True


class ScanIngestRequest(BaseModel):
    chat_id: str = ""
    sender_id: str = ""
    username: str = ""
    display_name: str = ""
    text: str = ""
    timestamp: Optional[int] = None


def create_scan_router(get_conn: Callable, auth_dep, shield_fn: Callable[[str], str]) -> APIRouter:
    router = APIRouter(prefix="/scan", tags=["scan"], dependencies=[Depends(auth_dep)])

    @router.get("/rules")
    def list_rules():
        with get_conn() as conn:
            rows = conn.execute(
                "SELECT id, name, expression, is_regex, sender_id, enabled, created_at FROM scan_rules ORDER BY id DESC"
            ).fetchall()
        rules = [
            {
                "id": r[0],
                "name": r[1],
                "expression": r[2],
                "is_regex": bool(r[3]),
                "sender_id": r[4],
                "enabled": bool(r[5]),
                "created_at": r[6],
            }
            for r in rows
        ]
        return make_card(
            title=f"NaviScan Rules ({len(rules)})",
            summary="\n".join(f"#{r['id']} {r['name']}: {r['expression'] or r['sender_id']}" for r in rules[:6]) or "No rules configured.",
            badges=["NAVISCAN", f"{len(rules)} RULES"],
            data={"rules": rules},
        )

    @router.post("/rules")
    def create_rule(req: ScanRuleCreate):
        if req.is_regex and req.expression:
            try:
                re.compile(req.expression)
            except re.error as exc:
                raise HTTPException(status_code=400, detail=f"Invalid regex: {exc}")
        with get_conn() as conn:
            cur = conn.execute(
                "INSERT INTO scan_rules(name, expression, is_regex, sender_id, enabled, created_at) VALUES(?, ?, ?, ?, ?, ?)",
                (req.name.strip(), req.expression.strip(), int(req.is_regex), req.sender_id.strip(), int(req.enabled), int(time.time())),
            )
            rule_id = cur.lastrowid
            conn.commit()
        return make_card(
            title="NaviScan Rule Created",
            summary=f"#{rule_id} {req.name}",
            badges=["NAVISCAN", "RULE"],
            data={"id": rule_id, "name": req.name},
        )

    @router.delete("/rules/{rule_id}")
    def delete_rule(rule_id: int):
        with get_conn() as conn:
            cur = conn.execute("DELETE FROM scan_rules WHERE id = ?", (rule_id,))
            conn.commit()
            if cur.rowcount == 0:
                raise HTTPException(status_code=404, detail="Rule not found")
        return make_card(
            title="Rule Deleted",
            summary=f"Deleted rule #{rule_id}",
            badges=["NAVISCAN"],
            data={"deleted_id": rule_id},
        )

    @router.post("/ingest")
    def ingest_message(req: ScanIngestRequest):
        import json

        ts = int(req.timestamp or time.time())
        if ts > 10_000_000_000:
            ts = ts // 1000
        entities = extract_entities(req.text)
        entities_json = json.dumps(entities, ensure_ascii=False)
        safe_text = shield_fn(req.text)
        matched_rules = []
        profile_changes = []

        with get_conn() as conn:
            if req.sender_id:
                last_username = conn.execute(
                    "SELECT new_value FROM scan_profile_changes WHERE user_id = ? AND field = 'username' ORDER BY id DESC LIMIT 1",
                    (req.sender_id,),
                ).fetchone()
                if req.username and (last_username is None or last_username[0] != req.username):
                    old_u = last_username[0] if last_username else ""
                    conn.execute(
                        "INSERT INTO scan_profile_changes(user_id, field, old_value, new_value, ts) VALUES(?, 'username', ?, ?, ?)",
                        (req.sender_id, old_u, req.username, ts),
                    )
                    if old_u:
                        profile_changes.append({"field": "username", "old": old_u, "new": req.username})

                last_name = conn.execute(
                    "SELECT new_value FROM scan_profile_changes WHERE user_id = ? AND field = 'display_name' ORDER BY id DESC LIMIT 1",
                    (req.sender_id,),
                ).fetchone()
                if req.display_name and (last_name is None or last_name[0] != req.display_name):
                    old_n = last_name[0] if last_name else ""
                    conn.execute(
                        "INSERT INTO scan_profile_changes(user_id, field, old_value, new_value, ts) VALUES(?, 'display_name', ?, ?, ?)",
                        (req.sender_id, old_n, req.display_name, ts),
                    )
                    if old_n:
                        profile_changes.append({"field": "display_name", "old": old_n, "new": req.display_name})

            rules = conn.execute(
                "SELECT id, name, expression, is_regex, sender_id FROM scan_rules WHERE enabled = 1"
            ).fetchall()
            for r_id, r_name, r_expr, r_regex, r_sender in rules:
                if match_rule(r_expr, bool(r_regex), r_sender, req.text, req.sender_id):
                    conn.execute(
                        "INSERT INTO scan_hits(rule_id, rule_name, chat_id, sender_id, username, text, entities_json, ts) "
                        "VALUES(?, ?, ?, ?, ?, ?, ?, ?)",
                        (r_id, r_name, req.chat_id, req.sender_id, req.username, safe_text, entities_json, ts),
                    )
                    matched_rules.append({"rule_id": r_id, "name": r_name})
            conn.commit()

        return make_card(
            title=f"NaviScan: {len(matched_rules)} Hit(s)",
            summary=f"Entities: {sum(len(v) for v in entities.values())} | Profile changes: {len(profile_changes)}",
            badges=["NAVISCAN", f"HITS:{len(matched_rules)}"],
            data={"matched_rules": matched_rules, "entities": entities, "profile_changes": profile_changes},
        )

    @router.get("/hits")
    def list_hits(limit: int = Query(30, ge=1, le=200)):
        import json

        with get_conn() as conn:
            rows = conn.execute(
                "SELECT id, rule_id, rule_name, chat_id, sender_id, username, text, entities_json, ts "
                "FROM scan_hits ORDER BY ts DESC, id DESC LIMIT ?",
                (limit,),
            ).fetchall()
        hits = [
            {
                "id": r[0],
                "rule_id": r[1],
                "rule_name": r[2],
                "chat_id": r[3],
                "sender_id": r[4],
                "username": r[5],
                "text": r[6],
                "entities": json.loads(r[7] or "{}"),
                "ts": r[8],
            }
            for r in rows
        ]
        return make_card(
            title=f"NaviScan Hits ({len(hits)})",
            summary="\n".join(f"[{h['rule_name']}] {h['text'][:70]}" for h in hits[:5]) or "No hits recorded.",
            badges=["NAVISCAN", f"{len(hits)}"],
            data={"hits": hits},
        )

    @router.get("/search")
    def search_hits(q: str = Query(""), limit: int = Query(20, ge=1, le=100)):
        fts = safe_fts_query(q)
        if not fts:
            return make_card("NaviScan Search", "Empty query.", ["NAVISCAN"], data={"hits": []})
        with get_conn() as conn:
            rows = conn.execute(
                "SELECT h.id, h.rule_name, h.sender_id, h.username, h.text, h.ts "
                "FROM scan_hits h JOIN scan_hits_fts f ON h.id = f.rowid "
                "WHERE scan_hits_fts MATCH ? ORDER BY h.ts DESC LIMIT ?",
                (fts, limit),
            ).fetchall()
        hits = [
            {"id": r[0], "rule_name": r[1], "sender_id": r[2], "username": r[3], "text": r[4], "ts": r[5]}
            for r in rows
        ]
        return make_card(
            title=f"NaviScan Search ({len(hits)})",
            summary="\n".join(f"[{h['rule_name']}] {h['text'][:70]}" for h in hits[:5]) or "No matches.",
            badges=["FTS5", f"{len(hits)}"],
            data={"hits": hits},
        )

    @router.get("/entity")
    def lookup_entity(q: str = Query(...)):
        target = q.strip()
        with get_conn() as conn:
            rows = conn.execute(
                "SELECT id, rule_name, sender_id, username, text, ts FROM scan_hits "
                "WHERE text LIKE ? OR entities_json LIKE ? ORDER BY ts DESC LIMIT 50",
                (f"%{target}%", f"%{target}%"),
            ).fetchall()
        matches = [
            {"id": r[0], "rule_name": r[1], "sender_id": r[2], "username": r[3], "text": r[4], "ts": r[5]}
            for r in rows
        ]
        return make_card(
            title=f"Entity Lookup: {shield_fn(target)}",
            summary=f"Found {len(matches)} linked hit(s).",
            badges=["ENTITY", f"{len(matches)}"],
            data={"query": shield_fn(target), "matches": matches},
        )

    @router.get("/profile/{user_id}")
    def get_profile_changes(user_id: str):
        with get_conn() as conn:
            rows = conn.execute(
                "SELECT id, field, old_value, new_value, ts FROM scan_profile_changes "
                "WHERE user_id = ? ORDER BY id DESC LIMIT 100",
                (user_id,),
            ).fetchall()
        changes = [
            {"id": r[0], "field": r[1], "old_value": r[2], "new_value": r[3], "ts": r[4]}
            for r in rows
        ]
        return make_card(
            title=f"Profile History: {user_id}",
            summary="\n".join(f"{c['field']}: {c['old_value']} → {c['new_value']}" for c in changes[:5]) or "No changes recorded.",
            badges=["PROFILE", f"{len(changes)}"],
            data={"user_id": user_id, "changes": changes},
        )

    return router
