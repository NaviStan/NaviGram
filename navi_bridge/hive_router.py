"""Hive / Matka / Dominator / Replicants / Navi-Recon router for NaviBridge v6.0."""

from __future__ import annotations

import hashlib
import ipaddress
import json
import socket
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from typing import Callable

from fastapi import APIRouter, Depends, HTTPException, Query
from pydantic import BaseModel, Field

from connectors_router import make_card

BLOCKED_RECON_HOSTS = {"169.254.169.254", "metadata.google.internal"}


def init_hive_schema(conn) -> None:
    conn.execute(
        "CREATE TABLE IF NOT EXISTS hive_tasks("
        "id INTEGER PRIMARY KEY AUTOINCREMENT, "
        "kind TEXT NOT NULL, "
        "payload_json TEXT NOT NULL, "
        "status TEXT NOT NULL DEFAULT 'queued', "
        "result_json TEXT NOT NULL DEFAULT '{}', "
        "created_at INTEGER NOT NULL, "
        "updated_at INTEGER NOT NULL)"
    )
    conn.commit()


def _validate_recon_url(raw_url: str) -> str:
    parsed = urllib.parse.urlsplit((raw_url or "").strip())
    if parsed.scheme.lower() not in ("http", "https") or not parsed.hostname:
        raise HTTPException(status_code=400, detail="Only http/https URLs with hostname are allowed")
    host = parsed.hostname.lower()
    if host in BLOCKED_RECON_HOSTS:
        raise HTTPException(status_code=400, detail="Metadata endpoint blocked by Navi Shield")
    try:
        ip = ipaddress.ip_address(host)
        if ip.is_link_local or ip.is_multicast:
            raise HTTPException(status_code=400, detail="Link-local/multicast target blocked")
    except ValueError:
        pass
    return raw_url.strip()


class HiveTaskRequest(BaseModel):
    kind: str = Field(..., min_length=1, max_length=64)
    payload: dict = Field(default_factory=dict)


class ReconPingRequest(BaseModel):
    targets: list[str] = Field(..., min_length=1, max_length=16)
    timeout_sec: float = Field(default=3.0, ge=0.5, le=10.0)


def create_hive_router(get_conn: Callable, auth_dep, shield_fn: Callable[[str], str]) -> APIRouter:
    router = APIRouter(tags=["hive"], dependencies=[Depends(auth_dep)])

    def _run_task_bg(task_id: int, kind: str, payload: dict) -> None:
        now = int(time.time())
        with get_conn() as conn:
            conn.execute("UPDATE hive_tasks SET status='running', updated_at=? WHERE id=?", (now, task_id))
            conn.commit()
        try:
            result = {
                "kind": kind,
                "processed_at": int(time.time()),
                "echo_keys": sorted(list(payload.keys())),
                "note": "Completed by Hive worker (safe local execution)",
            }
            status = "done"
        except Exception as exc:
            result = {"error": shield_fn(str(exc))}
            status = "error"
        with get_conn() as conn:
            conn.execute(
                "UPDATE hive_tasks SET status=?, result_json=?, updated_at=? WHERE id=?",
                (status, json.dumps(result, ensure_ascii=False), int(time.time()), task_id),
            )
            conn.commit()

    @router.post("/hive/task")
    def submit_task(req: HiveTaskRequest):
        now = int(time.time())
        safe_payload = json.loads(shield_fn(json.dumps(req.payload, ensure_ascii=False)))
        with get_conn() as conn:
            cur = conn.execute(
                "INSERT INTO hive_tasks(kind, payload_json, status, result_json, created_at, updated_at) "
                "VALUES(?, ?, 'queued', '{}', ?, ?)",
                (req.kind.strip(), json.dumps(safe_payload, ensure_ascii=False), now, now),
            )
            task_id = cur.lastrowid
            conn.commit()
        t = threading.Thread(target=_run_task_bg, args=(task_id, req.kind.strip(), safe_payload), daemon=True)
        t.start()
        return make_card(
            title=f"Hive Task #{task_id} Queued",
            summary=f"Kind: {req.kind} | Status: queued",
            badges=["HIVE", "QUEUED"],
            actions=[{"label": "Check Tasks", "type": "command", "payload": "/status"}],
            data={"id": task_id, "kind": req.kind, "status": "queued"},
        )

    @router.get("/hive/tasks")
    def list_tasks(limit: int = Query(30, ge=1, le=200)):
        with get_conn() as conn:
            rows = conn.execute(
                "SELECT id, kind, status, result_json, created_at, updated_at FROM hive_tasks ORDER BY id DESC LIMIT ?",
                (limit,),
            ).fetchall()
        tasks = [
            {
                "id": r[0],
                "kind": r[1],
                "status": r[2],
                "result": json.loads(r[3] or "{}"),
                "created_at": r[4],
                "updated_at": r[5],
            }
            for r in rows
        ]
        return make_card(
            title=f"Hive Tasks ({len(tasks)})",
            summary="\n".join(f"#{t['id']} [{t['status']}] {t['kind']}" for t in tasks[:6]) or "Queue is empty.",
            badges=["HIVE", f"{len(tasks)}"],
            data={"tasks": tasks},
        )

    @router.get("/dominator/manifest")
    def dominator_manifest():
        with get_conn() as conn:
            tables = ["knowledge_vault", "events_stream", "scan_rules", "scan_hits", "scan_profile_changes", "hive_tasks"]
            counts = {}
            digest_parts = []
            for tbl in tables:
                cnt = conn.execute(f"SELECT COUNT(*) FROM {tbl}").fetchone()[0]
                counts[tbl] = cnt
                digest_parts.append(f"{tbl}:{cnt}")
        state_hash = hashlib.sha256("|".join(digest_parts).encode("utf-8")).hexdigest()
        manifest = {
            "version": "6.0",
            "generated_at": int(time.time()),
            "counts": counts,
            "state_sha256": state_hash,
        }
        return make_card(
            title="Dominator Replication Manifest",
            summary=f"SHA-256: {state_hash[:16]}…\nVault: {counts['knowledge_vault']} | Events: {counts['events_stream']} | Tasks: {counts['hive_tasks']}",
            badges=["DOMINATOR", "SHA-256"],
            actions=[{"label": "Copy Digest", "type": "copy", "payload": state_hash}],
            data=manifest,
        )

    @router.post("/recon/ping")
    def recon_ping(req: ReconPingRequest):
        results = []
        for raw in req.targets:
            target = _validate_recon_url(raw)
            start = time.monotonic()
            reachable = False
            status_code = 0
            err_msg = ""
            try:
                r = urllib.request.Request(target, method="HEAD", headers={"User-Agent": "NaviRecon/6.0"})
                with urllib.request.urlopen(r, timeout=req.timeout_sec) as resp:
                    status_code = resp.status
                    reachable = 200 <= resp.status < 500
            except urllib.error.HTTPError as exc:
                status_code = exc.code
                reachable = True
            except (urllib.error.URLError, socket.timeout, OSError) as exc:
                err_msg = shield_fn(str(exc))
            latency_ms = int((time.monotonic() - start) * 1000)
            results.append({
                "target": shield_fn(target),
                "reachable": reachable,
                "status_code": status_code,
                "latency_ms": latency_ms,
                "error": err_msg,
            })

        ok_count = sum(1 for r in results if r["reachable"])
        summary = "\n".join(
            f"{'OK' if r['reachable'] else 'DOWN'} ({r['latency_ms']}ms) {r['target']}"
            for r in results
        )
        return make_card(
            title=f"Navi-Recon ({ok_count}/{len(results)} UP)",
            summary=summary,
            badges=["RECON", f"{ok_count}/{len(results)}"],
            data={"results": results},
        )

    return router
