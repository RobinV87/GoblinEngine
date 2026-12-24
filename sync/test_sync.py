import tempfile
import threading
import unittest
from pathlib import Path
from http.server import HTTPServer
from cryptography.exceptions import InvalidTag
from client import Client, encrypt, decrypt, encode_key, decode_key, new_file
from server import Vault, handler


class SyncTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.token = "a" * 43
        self.key = bytes(range(32))
        self.vault = Vault(Path(self.temp.name) / "vault.db", quota=4096)
        self.server = HTTPServer(("127.0.0.1", 0), handler(self.vault, self.token))
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.endpoint = f"http://127.0.0.1:{self.server.server_port}"
        self.client = Client(self.endpoint, self.token)

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join()
        self.temp.cleanup()

    def test_head_revision_probe(self):
        import urllib.request
        import urllib.error
        url = self.endpoint + "/v1/apps/bookgoblin/snapshots/latest"
        request = urllib.request.Request(url, method="HEAD", headers={"Authorization": "Bearer " + self.token})
        with self.assertRaises(urllib.error.HTTPError) as missing:
            urllib.request.urlopen(request, timeout=5)
        self.assertEqual(missing.exception.code, 404)
        self.assertEqual(missing.exception.headers["X-Goblin-Revision"], "0")
        missing.exception.close()
        self.client.push("bookgoblin", 0, self.key, b"notes")
        with urllib.request.urlopen(request, timeout=5) as response:
            self.assertEqual(response.status, 200)
            self.assertEqual(response.headers["X-Goblin-Revision"], "1")
            self.assertEqual(response.read(), b"")
        with self.assertRaises(urllib.error.HTTPError) as unauthorized:
            urllib.request.urlopen(urllib.request.Request(url, method="HEAD"), timeout=5)
        self.assertEqual(unauthorized.exception.code, 401)
        unauthorized.exception.close()

    def test_device_loss_and_conflict(self):
        self.assertEqual(self.client.push("bookgoblin", 0, self.key, b"notes"), 1)
        self.assertEqual(self.client.push("bookgoblin", 1, self.key, b"more notes"), 2)
        with self.assertRaisesRegex(RuntimeError, "Conflict"):
            self.client.push("bookgoblin", 1, self.key, b"stale edit")
        other_device = Client(self.endpoint, self.token)
        self.assertEqual(other_device.pull("bookgoblin", self.key), (2, b"more notes"))
        self.assertEqual(other_device.pull("bookgoblin", self.key, 1), (1, b"notes"))
        self.assertEqual(other_device.list(), [{"app":"bookgoblin","revision":2}])
        self.assertEqual(len(other_device.list("bookgoblin")), 2)
        self.assertNotIn(b"more notes", self.vault.get("bookgoblin", "latest")[1])

    def test_wrong_token_key_and_quota(self):
        with self.assertRaisesRegex(RuntimeError, "401"):
            Client(self.endpoint, "b" * 43).list()
        self.client.push("reader", 0, self.key, b"first")
        with self.assertRaises(InvalidTag):
            self.client.pull("reader", bytes(32))
        with self.assertRaisesRegex(RuntimeError, "507"):
            self.client.push("reader", 1, self.key, b"x" * 4096)
        self.assertEqual(self.client.pull("reader", self.key), (1, b"first"))
        with self.assertRaisesRegex(ValueError, "rollback"):
            self.client.pull("reader", self.key, minimum=2)

    def test_cross_language_vector_and_tamper(self):
        vector = bytes.fromhex("47533031000102030405060708090a0b006db477ac8b9162e322b7e2df9d1d1feca6e2469119361051139cd4ff50c9afad0e067c8acf48ffd50816")
        self.assertEqual(decrypt("bookgoblin", 7, self.key, vector), b"GoblinSync interoperability")
        self.assertEqual(decode_key(encode_key(self.key)), self.key)
        packet = encrypt("reader", 0, self.key, b"abc")
        with self.assertRaises(InvalidTag):
            decrypt("reader", 1, self.key, packet)
        with self.assertRaises(InvalidTag):
            decrypt("reader", 0, self.key, packet[:-1] + bytes([packet[-1] ^ 1]))

    def test_recovery_never_overwrites(self):
        file = Path(self.temp.name) / "recover.zip"
        new_file(file, b"first")
        with self.assertRaises(FileExistsError):
            new_file(file, b"second")
        self.assertEqual(file.read_bytes(), b"first")


if __name__ == "__main__":
    unittest.main()
