"""GoblinSync v1 single-vault server. Only opaque encrypted snapshots are stored."""
import hmac
from contextlib import contextmanager
import json
import os
import re
import sqlite3
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

MAX_ENVELOPE = 32 * 1024 * 1024 + 32
APP = r"[a-z][a-z0-9._-]{0,79}"
ROUTE = re.compile(r"/v1/apps/(" + APP + r")/snapshots(?:/(latest|[1-9][0-9]{0,18}))?")
TOKEN = re.compile(r"[A-Za-z0-9_-]{43,128}")
DEFAULT_QUOTA = 512 * 1024 * 1024


class Vault:
    def __init__(self, path, quota=DEFAULT_QUOTA):
        self.path = str(path)
        self.quota = int(quota)
        if not 1 <= self.quota <= 1024 ** 4:
            raise ValueError("Invalid vault quota")
        with self.connect() as db:
            db.execute("PRAGMA journal_mode=WAL")
            db.execute("""CREATE TABLE IF NOT EXISTS snapshots(
                app TEXT NOT NULL, revision INTEGER NOT NULL,
                envelope BLOB NOT NULL, created TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                PRIMARY KEY(app, revision))""")

    @contextmanager
    def connect(self):
        db = sqlite3.connect(self.path, timeout=5)
        try:
            db.execute("PRAGMA synchronous=FULL")
            with db:
                yield db
        finally:
            db.close()

    def append(self, app, parent, envelope):
        if not re.fullmatch(APP, app) or not 0 <= parent < 2**63 - 1:
            raise ValueError("Invalid app or parent")
        if not 33 <= len(envelope) <= MAX_ENVELOPE or envelope[:4] != b"GS01":
            raise ValueError("Invalid envelope")
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            latest = db.execute("SELECT COALESCE(MAX(revision),0) FROM snapshots WHERE app=?", (app,)).fetchone()[0]
            if latest != parent:
                return 409, latest
            size = db.execute("SELECT COALESCE(SUM(length(envelope)),0) FROM snapshots").fetchone()[0]
            count = db.execute("SELECT COUNT(*) FROM snapshots").fetchone()[0]
            if size + len(envelope) > self.quota or count >= 10000:
                return 507, latest
            revision = parent + 1
            db.execute("INSERT INTO snapshots(app,revision,envelope) VALUES(?,?,?)", (app, revision, envelope))
            return 201, revision

    def latest_revision(self, app):
        with self.connect() as db:
            return db.execute("SELECT COALESCE(MAX(revision),0) FROM snapshots WHERE app=?", (app,)).fetchone()[0]

    def apps(self):
        with self.connect() as db:
            return [{"app": a, "revision": r} for a, r in db.execute(
                "SELECT app,MAX(revision) FROM snapshots GROUP BY app ORDER BY app")]

    def history(self, app):
        with self.connect() as db:
            return [{"revision": r, "bytes": n, "created_utc": t} for r,n,t in db.execute(
                "SELECT revision,length(envelope),created FROM snapshots WHERE app=? ORDER BY revision DESC", (app,))]

    def get(self, app, revision):
        with self.connect() as db:
            if revision == "latest":
                return db.execute("SELECT revision,envelope FROM snapshots WHERE app=? ORDER BY revision DESC LIMIT 1", (app,)).fetchone()
            number = int(revision)
            if number >= 2**63:
                return None
            return db.execute("SELECT revision,envelope FROM snapshots WHERE app=? AND revision=?", (app,number)).fetchone()


def handler(vault, token):
    if not TOKEN.fullmatch(token):
        raise ValueError("Set a high-entropy GOBLINSYNC_TOKEN (43+ URL-safe characters)")

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.0"
        server_version = "GoblinSync/0.1"
        def setup(self):
            super().setup()
            self.connection.settimeout(20)

        def reply(self, status, body=b"", content_type="application/json", revision=None):
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            if revision is not None:
                self.send_header("X-Goblin-Revision", str(revision))
            self.end_headers()
            if self.command != "HEAD":
                self.wfile.write(body)

        def json_reply(self, status, value, revision=None):
            self.reply(status, json.dumps(value, separators=(",", ":")).encode(), revision=revision)

        def authorized(self):
            # Use byte comparison; malformed Unicode headers never cause a crash.
            supplied = self.headers.get("Authorization", "").encode("latin-1", errors="replace")
            expected = ("Bearer " + token).encode("ascii")
            if not hmac.compare_digest(supplied, expected):
                self.json_reply(401, {"error":"unauthorized"})
                return False
            return True

        def do_HEAD(self):
            if not self.authorized():
                return
            match = ROUTE.fullmatch(self.path)
            if not match or match.group(2) != "latest":
                self.reply(404)
                return
            try:
                revision = vault.latest_revision(match.group(1))
                self.reply(200 if revision else 404, revision=revision)
            except sqlite3.Error:
                self.reply(503)

        def do_GET(self):
            if not self.authorized():
                return
            try:
                if self.path == "/v1/apps":
                    self.json_reply(200, vault.apps())
                    return
                match = ROUTE.fullmatch(self.path)
                if not match:
                    self.json_reply(404, {"error":"not found"})
                    return
                app, revision = match.groups()
                if revision is None:
                    self.json_reply(200, vault.history(app))
                    return
                row = vault.get(app, revision)
                if row is None:
                    self.json_reply(404, {"error":"snapshot not found"})
                else:
                    self.reply(200, row[1], "application/octet-stream", row[0])
            except sqlite3.Error:
                self.json_reply(503, {"error":"storage unavailable"})

        def do_POST(self):
            if not self.authorized():
                return
            match = ROUTE.fullmatch(self.path)
            if not match or match.group(2) is not None:
                self.json_reply(404, {"error":"not found"})
                return
            lengths = self.headers.get_all("Content-Length", [])
            parents = self.headers.get_all("X-Goblin-Parent", [])
            if (self.headers.get("Transfer-Encoding") or len(lengths) != 1 or len(parents) != 1
                or not re.fullmatch(r"[0-9]{1,10}", lengths[0])
                or not re.fullmatch(r"0|[1-9][0-9]{0,18}", parents[0])):
                self.json_reply(400, {"error":"length and expected parent required"})
                return
            size, parent = int(lengths[0]), int(parents[0])
            if not 33 <= size <= MAX_ENVELOPE:
                self.json_reply(413, {"error":"invalid snapshot size"})
                return
            if parent >= 2**63 - 1:
                self.json_reply(400, {"error":"invalid parent"})
                return
            try:
                envelope = self.rfile.read(size)
                if len(envelope) != size:
                    self.json_reply(400, {"error":"incomplete snapshot"})
                    return
                status, revision = vault.append(match.group(1), parent, envelope)
                self.json_reply(status, {"revision":revision, **(
                    {"error":"stale parent; download and reconcile first"} if status == 409 else
                    {"error":"vault quota reached; no data deleted"} if status == 507 else {})}, revision)
            except ValueError:
                self.json_reply(400, {"error":"invalid envelope"})
            except sqlite3.Error:
                self.json_reply(503, {"error":"storage unavailable"})
            except (TimeoutError, ConnectionError):
                self.close_connection = True

        def log_message(self, format, *args):
            # Do not log request headers, tokens, body or app identifiers.
            pass

    return Handler


def main():
    directory = Path(os.environ.get("GOBLINSYNC_DATA", "./data"))
    directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    token_file = os.environ.get("GOBLINSYNC_TOKEN_FILE")
    token = Path(token_file).read_text().strip() if token_file else os.environ.get("GOBLINSYNC_TOKEN", "")
    vault = Vault(directory / "vault.sqlite3", int(os.environ.get("GOBLINSYNC_QUOTA", DEFAULT_QUOTA)))
    with HTTPServer((os.environ.get("GOBLINSYNC_BIND", "127.0.0.1"), int(os.environ.get("GOBLINSYNC_PORT", "8765"))), handler(vault, token)) as server:
        print("GoblinSync listening; keep behind HTTPS or a trusted tunnel", flush=True)
        server.serve_forever()


if __name__ == "__main__":
    main()
