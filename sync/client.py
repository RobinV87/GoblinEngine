"""Reference GoblinSync client. Use an app's existing portable backup as input."""
import argparse
import base64
import json
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

MAX = 32 * 1024 * 1024
APP = re.compile(r"[a-z][a-z0-9._-]{0,79}")


def encode_key(key):
    return base64.urlsafe_b64encode(key).decode("ascii").rstrip("=")


def decode_key(value):
    if not re.fullmatch(r"[A-Za-z0-9_-]{43}", value):
        raise ValueError("Invalid recovery key")
    key = base64.urlsafe_b64decode(value + "=")
    if len(key) != 32 or encode_key(key) != value:
        raise ValueError("Invalid recovery key")
    return key


def aad(app, parent):
    if not APP.fullmatch(app) or not 0 <= parent < 2**63 - 1:
        raise ValueError("Invalid application ID or parent revision")
    return f"goblinsync:v1\n{app}\n{parent}".encode()


def encrypt(app, parent, key, data):
    if len(key) != 32 or not 1 <= len(data) <= MAX:
        raise ValueError("Invalid key or snapshot size")
    nonce = os.urandom(12)
    return b"GS01" + nonce + AESGCM(key).encrypt(nonce, data, aad(app, parent))


def decrypt(app, parent, key, envelope):
    if len(key) != 32 or not 33 <= len(envelope) <= MAX + 32 or envelope[:4] != b"GS01":
        raise ValueError("Invalid envelope")
    return AESGCM(key).decrypt(envelope[4:16], envelope[16:], aad(app, parent))


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class Client:
    def __init__(self, endpoint, token):
        url = urllib.parse.urlsplit(endpoint)
        if (url.scheme not in ("https", "http") or not url.hostname or url.username is not None
            or url.password is not None or url.path not in ("", "/") or url.query or url.fragment):
            raise ValueError("Invalid server URL")
        if url.scheme == "http" and url.hostname not in ("127.0.0.1", "::1", "localhost"):
            raise ValueError("HTTPS required outside loopback")
        if not re.fullmatch(r"[A-Za-z0-9_-]{43,128}", token):
            raise ValueError("Invalid access token")
        self.base = endpoint.rstrip("/")
        self.token = token
        self.opener = urllib.request.build_opener(NoRedirect(), urllib.request.ProxyHandler({}))

    def request(self, path, body=None, parent=None, limit=MAX + 32):
        headers = {"Authorization": "Bearer " + self.token, "Accept-Encoding": "identity"}
        if body is not None:
            headers["Content-Type"] = "application/octet-stream"
            headers["X-Goblin-Parent"] = str(parent)
        req = urllib.request.Request(self.base + path, data=body, headers=headers)
        try:
            with self.opener.open(req, timeout=30) as response:
                declared = int(response.headers.get("Content-Length", "-1"))
                if not 0 <= declared <= limit:
                    raise ValueError("Invalid response size")
                data = response.read(declared + 1)
                if len(data) != declared:
                    raise ValueError("Truncated response")
                return response.status, response.headers, data
        except urllib.error.HTTPError as error:
            revision = error.headers.get("X-Goblin-Revision", "?")
            if error.code == 409:
                raise RuntimeError(f"Conflict: server revision {revision}. Reconcile before pushing.") from None
            raise RuntimeError(f"GoblinSync HTTP {error.code}") from None

    @staticmethod
    def path(app):
        if not APP.fullmatch(app):
            raise ValueError("Invalid app ID")
        return "/v1/apps/" + app + "/snapshots"

    def push(self, app, parent, key, data):
        status, headers, _ = self.request(self.path(app), encrypt(app, parent, key, data), parent, 1024)
        revision = int(headers["X-Goblin-Revision"])
        if status != 201 or revision != parent + 1:
            raise ValueError("Unexpected revision")
        return revision

    def pull(self, app, key, revision=None, minimum=0):
        if revision is not None and revision <= 0 or minimum < 0:
            raise ValueError("Invalid revision")
        _, headers, data = self.request(self.path(app) + "/" + (str(revision) if revision else "latest"))
        actual = int(headers["X-Goblin-Revision"])
        if actual <= 0 or (revision is not None and actual != revision) or (revision is None and actual < minimum):
            raise ValueError("Unexpected revision; possible rollback")
        return actual, decrypt(app, actual - 1, key, data)

    def list(self, app=None):
        _, _, data = self.request(self.path(app) if app else "/v1/apps", limit=2 * 1024 * 1024)
        return json.loads(data)


def new_file(path, data):
    # Exclusive creation; never destroy an existing backup or recovery key.
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    try:
        with os.fdopen(fd, "wb") as stream:
            stream.write(data)
            stream.flush()
            os.fsync(stream.fileno())
    except BaseException:
        Path(path).unlink(missing_ok=True)
        raise


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--server", default="http://127.0.0.1:8765")
    parser.add_argument("--key-file", default="recovery.key")
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("keygen")
    commands.add_parser("apps")
    history = commands.add_parser("history")
    history.add_argument("app")
    push = commands.add_parser("push")
    push.add_argument("app")
    push.add_argument("file")
    push.add_argument("--parent", type=int, required=True)
    pull = commands.add_parser("pull")
    pull.add_argument("app")
    pull.add_argument("file")
    pull.add_argument("--revision", type=int)
    pull.add_argument("--minimum", type=int, default=0)
    args = parser.parse_args()
    if args.command == "keygen":
        new_file(args.key_file, (encode_key(os.urandom(32)) + "\n").encode())
        print("Recovery key created. Keep an offline copy; losing it means losing access.")
        return
    client = Client(args.server, os.environ.get("GOBLINSYNC_TOKEN", ""))
    if args.command in ("apps", "history"):
        print(json.dumps(client.list(getattr(args, "app", None)), indent=2))
        return
    key = decode_key(Path(args.key_file).read_text().strip())
    if args.command == "push":
        with open(args.file, "rb") as stream:
            data = stream.read(MAX + 1)
        print("Stored revision", client.push(args.app, args.parent, key, data))
    else:
        revision, data = client.pull(args.app, key, args.revision, args.minimum)
        new_file(args.file, data)
        print("Recovered revision", revision, "to a new file. Import through the app.")


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        # Never print key material or authorization headers.
        print("GoblinSync:", str(error) or type(error).__name__, file=sys.stderr)
        sys.exit(1)
