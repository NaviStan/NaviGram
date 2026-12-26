"""Automated test suite for NaviBridge v6.0 (stdlib unittest + tempfile + real uvicorn HTTP)."""

from __future__ import annotations

import json
import os
import socket
import sys
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
from pathlib import Path

BRIDGE_DIR = Path(__file__).resolve().parent
if str(BRIDGE_DIR) not in sys.path:
    sys.path.insert(0, str(BRIDGE_DIR))

import uvicorn

import connectors_router
import navi_bridge
import scan_router


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


class NaviBridgeTests(unittest.TestCase):
    def setUp(self) -> None:
        self.tmpdir = tempfile.TemporaryDirectory(prefix="navibridge_test_")
        self.db_path = os.path.join(self.tmpdir.name, "bridge.db")
        self.backup_dir = os.path.join(self.tmpdir.name, "backups")
        self.token = "unit-test-token-987654"
        self.app = navi_bridge.create_app(
            db_path=self.db_path,
            config_override={"backup_dir": self.backup_dir, "navi_token": self.token},
        )
        self.port = _free_port()
        cfg = uvicorn.Config(self.app, host="127.0.0.1", port=self.port, log_level="warning")
        self.server = uvicorn.Server(cfg)
        self.thread = threading.Thread(target=self.server.run, daemon=True)
        self.thread.start()
        self.base = f"http://127.0.0.1:{self.port}"
        for _ in range(40):
            try:
                self._req("GET", "/health", auth=False)
                break
            except Exception:
                time.sleep(0.05)

    def tearDown(self) -> None:
        self.server.should_exit = True
        self.thread.join(timeout=3.0)
        self.tmpdir.cleanup()

    def _req(self, method: str, path: str, body: dict | None = None, auth: bool = True, token_override: str | None = None):
        data = json.dumps(body).encode("utf-8") if body is not None else None
        headers = {"Accept": "application/json"}
        if body is not None:
            headers["Content-Type"] = "application/json"
        if auth:
            headers["X-NAVI-Token"] = token_override if token_override is not None else self.token
        req = urllib.request.Request(self.base + path, data=data, headers=headers, method=method)
        try:
            with urllib.request.urlopen(req, timeout=5) as resp:
                return resp.status, json.loads(resp.read().decode("utf-8"))
        except urllib.error.HTTPError as exc:
            raw = exc.read().decode("utf-8")
            try:
                return exc.code, json.loads(raw)
            except Exception:
                return exc.code, {"detail": raw}

    def test_auth_enforced_with_hmac(self):
        code_missing, _ = self._req("POST", "/core/remember", {"content": "secret", "tag": "t"}, auth=False)
        self.assertEqual(code_missing, 401)
        code_bad, _ = self._req("POST", "/core/remember", {"content": "secret", "tag": "t"}, token_override="wrong")
        self.assertEqual(code_bad, 401)
        code_ok, data = self._req("POST", "/core/remember", {"content": "allowed memory", "tag": "ops"})
        self.assertEqual(code_ok, 200)
        self.assertTrue(data["ok"])
        self.assertEqual(data["schema"], "1")

    def test_stack_guard_redacts_pii_and_keys(self):
        sample = (
            "X-NAVI-Token: tok_abc123 "
            "Bearer eyJhbGciOiJIUzI1NiJ9.payload "
            "AIzaSyDummyKeyValue123456789012345 "
            "sk-or-v1-1234567890abcdef123456 "
            "12345678:ABCDEFGHIJKLMNOPQRSTUVWXYZ123456 "
            "user@example.org +380501234567 192.168.10.22 10.0.0.5 127.0.0.1"
        )
        red = navi_bridge.stack_guard(sample)
        for leak in [
            "tok_abc123",
            "eyJhbGciOiJIUzI1NiJ9",
            "AIzaSyDummyKeyValue123456789012345",
            "sk-or-v1-1234567890abcdef123456",
            "12345678:ABCDEFGHIJKLMNOPQRSTUVWXYZ123456",
            "user@example.org",
            "+380501234567",
            "192.168.10.22",
            "10.0.0.5",
        ]:
            self.assertNotIn(leak, red)
        self.assertIn("127.0.0.1", red)

    def test_core_vault_fts5_ai_cascade_backup_and_command(self):
        self._req("POST", "/core/remember", {"content": "orbital beacon ready", "tag": "space"})
        code_dup, dup_res = self._req("POST", "/core/remember", {"content": "orbital beacon ready", "tag": "space"})
        self.assertEqual(code_dup, 200)
        self.assertFalse(dup_res["data"]["inserted"])

        code_q, q_res = self._req("GET", "/core/query?q=beacon&limit=5")
        self.assertEqual(code_q, 200)
        self.assertEqual(len(q_res["data"]["items"]), 1)

        code_chat, chat_res = self._req("POST", "/ai/chat", {"message": "orbital", "use_memory": True})
        self.assertEqual(code_chat, 200)
        self.assertEqual(chat_res["data"]["provider"], "offline_fts5")
        self.assertIn("beacon", chat_res["data"]["reply"])

        code_agent, agent_res = self._req("POST", "/agent/run", {"goal": "check beacon"})
        self.assertEqual(code_agent, 200)
        self.assertEqual(agent_res["schema"], "1")

        code_cmd, cmd_res = self._req("POST", "/command", {"command": "/status"})
        self.assertEqual(code_cmd, 200)
        self.assertEqual(cmd_res["data"]["vault_count"], 1)

        code_bk, bk_res = self._req("POST", "/core/backup")
        self.assertEqual(code_bk, 200)
        self.assertEqual(len(bk_res["data"]["sha256"]), 64)
        self.assertTrue(os.path.isfile(os.path.join(self.backup_dir, bk_res["data"]["file"])))

    def test_connectors_sanitize_dedup_rss_and_retention(self):
        # Dangerous URL rejected
        code_bad, _ = self._req("POST", "/connectors/ingest", {"url": "javascript:alert(1)", "title": "x"})
        self.assertEqual(code_bad, 400)

        # YouTube sanitized + classified
        code1, res1 = self._req("POST", "/connectors/ingest", {
            "source": "web",
            "url": "https://youtu.be/xyz123?si=track&utm_source=tg&t=42",
            "title": "Demo Video",
            "text": "Watch this",
        })
        self.assertEqual(code1, 200)
        self.assertEqual(res1["data"]["source"], "youtube")
        self.assertEqual(res1["data"]["url"], "https://youtu.be/xyz123?t=42")
        self.assertTrue(res1["data"]["inserted"])

        # Duplicate skipped
        _, res2 = self._req("POST", "/connectors/ingest", {
            "source": "web",
            "url": "https://youtu.be/xyz123?t=42",
            "title": "Demo Video",
            "text": "Watch this",
        })
        self.assertFalse(res2["data"]["inserted"])

        # Old event (> 30 days) gets pruned
        old_ts = int(time.time()) - (35 * 24 * 3600)
        self._req("POST", "/connectors/ingest", {
            "source": "web",
            "url": "https://example.org/old",
            "title": "Expired",
            "text": "Stale record",
            "timestamp": old_ts,
        })
        _, feed = self._req("GET", "/connectors/feed?source=all&q=Demo&limit=10")
        self.assertEqual(len(feed["data"]["events"]), 1)

        # RSS ingestion
        rss_xml = """<rss version="2.0"><channel><item><title>Feed Item</title>
        <link>https://example.com/post?fbclid=111&amp;id=7</link>
        <description>Fresh update</description></item></channel></rss>"""
        code_rss, rss_res = self._req("POST", "/connectors/rss", {"feed_url": "https://example.com/rss.xml", "xml_content": rss_xml})
        self.assertEqual(code_rss, 200)
        self.assertEqual(rss_res["data"]["inserted"], 1)

        self.assertIsNone(connectors_router.sanitize_url("intent://scan/#Intent;end"))
        self.assertIsNone(connectors_router.sanitize_url("file:///etc/passwd"))

    def test_scan_rules_entities_and_profile_history(self):
        c1, r1 = self._req("POST", "/scan/rules", {"name": "Alert", "expression": '+radar -drill "sector north"'})
        self.assertEqual(c1, 200)
        self.assertGreater(r1["data"]["id"], 0)
        self._req("POST", "/scan/rules", {"name": "RegexCode", "expression": r"OP-\d{3}", "is_regex": True, "sender_id": "77"})

        # Excluded word "-drill" should NOT match Alert
        _, miss = self._req("POST", "/scan/ingest", {"sender_id": "77", "username": "u1", "display_name": "One", "text": "radar drill sector north"})
        self.assertEqual(len(miss["data"]["matched_rules"]), 0)

        # Matching Alert + RegexCode + entities + profile change
        _, hit = self._req("POST", "/scan/ingest", {
            "sender_id": "77",
            "username": "u2",
            "display_name": "Two",
            "text": "radar sector north OP-404 @ops_bot ops@example.org +380509998877 https://example.org/a?ref=x",
        })
        self.assertEqual(len(hit["data"]["matched_rules"]), 2)
        self.assertIn("ops_bot", hit["data"]["entities"]["usernames"])
        self.assertIn("ops@example.org", hit["data"]["entities"]["emails"])
        self.assertEqual(len(hit["data"]["profile_changes"]), 2)

        _, search = self._req("GET", "/scan/search?q=radar")
        self.assertEqual(len(search["data"]["hits"]), 2)
        _, ent = self._req("GET", "/scan/entity?q=ops_bot")
        self.assertEqual(len(ent["data"]["matches"]), 2)
        _, prof = self._req("GET", "/scan/profile/77")
        self.assertEqual(len(prof["data"]["changes"]), 4)
        self.assertTrue(scan_router.match_rule('+alpha "beta gamma"', False, "", "alpha beta gamma", ""))

    def test_hive_dominator_and_recon_guard(self):
        c_t, t_res = self._req("POST", "/hive/task", {"kind": "index_sync", "payload": {"scope": "local"}})
        self.assertEqual(c_t, 200)
        time.sleep(0.15)
        _, list_res = self._req("GET", "/hive/tasks")
        self.assertEqual(list_res["data"]["tasks"][0]["status"], "done")

        _, man = self._req("GET", "/dominator/manifest")
        self.assertEqual(len(man["data"]["state_sha256"]), 64)
        self.assertEqual(man["data"]["counts"]["hive_tasks"], 1)

        # Metadata endpoint blocked
        c_block, _ = self._req("POST", "/recon/ping", {"targets": ["http://169.254.169.254/latest/meta-data/"]})
        self.assertEqual(c_block, 400)

        # Self health target reachable
        c_ping, p_res = self._req("POST", "/recon/ping", {"targets": [f"{self.base}/health"]})
        self.assertEqual(c_ping, 200)
        self.assertTrue(p_res["data"]["results"][0]["reachable"])


if __name__ == "__main__":
    unittest.main()
