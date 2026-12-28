"""Tests for the separate graph delivery process (sign + stage, never the model)."""
import base64
from contextlib import ExitStack, contextmanager
import hashlib
from http.client import HTTPConnection
from http.server import ThreadingHTTPServer
from threading import Thread
import importlib.util
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
import unittest
from unittest.mock import patch

from scripts.recommend.serve_graph import Handler

SPEC = importlib.util.spec_from_file_location(
    "deliver_graph", Path(__file__).parents[1] / "recommend/deliver_graph.py")
delivery = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(delivery)

OPENSSL = shutil.which("openssl")
NOW = time.time_ns() // 1_000_000


def graph_bytes(**overrides):
    payload = {
        "schemaVersion": 1,
        "model": "minishlab/potion-multilingual-128M",
        "revision": "a" * 40,
        "catalogSha256": "b" * 64,
        "generatedAt": NOW,
        "expiresAt": NOW + 604_800_000,
        "workKeys": ["a", "b"],
        "neighbors": [[[1, 0.5]], [[0, 0.5]]],
    }
    payload.update(overrides)
    return json.dumps(payload, separators=(",", ":")).encode()


@unittest.skipIf(OPENSSL is None, "openssl is required for graph signing tests")
class DeliveryTest(unittest.TestCase):
    def setUp(self):
        self.directory = Path(tempfile.mkdtemp())
        self.key = self.directory / "graph-key.pem"
        self.public = self.directory / "graph-key.pub.pem"
        subprocess.run([OPENSSL, "ecparam", "-name", "prime256v1", "-genkey", "-noout",
                        "-out", str(self.key)], check=True, capture_output=True)
        subprocess.run([OPENSSL, "ec", "-in", str(self.key), "-pubout",
                        "-out", str(self.public)], check=True, capture_output=True)
        self.graph = self.directory / "graph.json"
        self.graph.write_bytes(graph_bytes())
        self.output = self.directory / "store"

    def tearDown(self):
        shutil.rmtree(self.directory, ignore_errors=True)

    def test_delivers_exact_bytes_and_a_verifiable_signature(self):
        result = delivery.deliver(self.graph, self.key, self.public, self.output)
        delivered = Path(result["graph"]).read_bytes()
        envelope = json.loads(delivered)
        captured = self.directory / "captured.json"
        captured.write_bytes(envelope["graph"].encode("utf-8"))
        self.assertEqual(self.graph.read_bytes(), captured.read_bytes())
        signature = base64.b64decode(envelope["signature"])
        self.assertTrue(delivery.verify(captured, self.public, signature))
        self.assertEqual(f'W/"{hashlib.sha256(captured.read_bytes()).hexdigest()}"', result["etag"])
        self.assertEqual(len(delivered), result["bytes"])
        self.assertEqual(1, envelope["formatVersion"])

    @contextmanager
    def local_server(self):
        class LocalGraph(Handler):
            store = self.output

        with ThreadingHTTPServer(("127.0.0.1", 0), LocalGraph) as server, ExitStack() as cleanup:
            thread = Thread(target=server.serve_forever, daemon=True)
            thread.start()
            cleanup.callback(thread.join, 5)
            cleanup.callback(server.shutdown)

            def request(tag=None, method="GET"):
                connection = HTTPConnection(*server.server_address, timeout=5)
                try:
                    headers = {"If-None-Match": tag} if tag else {}
                    connection.request(method, "/graph.json", headers=headers)
                    response = connection.getresponse()
                    return response.status, response.getheader("ETag"), response.read()
                finally:
                    connection.close()

            yield request

    def test_conditional_download_reuses_graph_after_resigning_but_serves_changed_content(self):
        result = delivery.deliver(self.graph, self.key, self.public, self.output)
        with self.local_server() as request:
            tag = result["etag"]
            self.assertEqual((200, tag, Path(result["graph"]).read_bytes()), request())
            delivery.deliver(self.graph, self.key, self.public, self.output)
            self.assertEqual((304, tag, b""), request(tag))
            self.graph.write_bytes(graph_bytes(generatedAt=NOW + 1))
            newer = delivery.deliver(self.graph, self.key, self.public, self.output)
            self.assertNotEqual(tag, newer["etag"])
            self.assertEqual((200, newer["etag"], Path(newer["graph"]).read_bytes()), request(tag))

    def test_rejects_malformed_or_stale_graphs_before_signing(self):
        invalid = [
            {"model": "intfloat/multilingual-e5-small"},
            {"schemaVersion": True}, {"revision": "A" * 40}, {"catalogSha256": "b" * 63},
            {"generatedAt": False}, {"generatedAt": -1}, {"generatedAt": NOW + .5},
            {"expiresAt": NOW}, {"expiresAt": 2 ** 53}, {"expiresAt": NOW + 604_800_001},
            {"generatedAt": NOW + 300_001, "expiresAt": NOW + 500_000},
            {"generatedAt": NOW - 100, "expiresAt": NOW - 1},
            {"workKeys": ["a", "a"]}, {"workKeys": ["a", "   "]},
            {"workKeys": ["a", "😀" * 257]}, {"workKeys": ["a", {"uid": "secret"}]},
            {"neighbors": [[], {}]}, {"neighbors": [[], []] * 2},
            {"workKeys": list(map(str, range(34))), "neighbors": [
                [[target, .5] for target in range(1, 34)]] + [[]] * 33},
        ]
        for edge in ([1], [1, .5, {"uid": "secret"}], {"uid": "secret"}, [True, .5],
                     [0, .5], [2, .5], [-1, .5], [1.5, .5], [1, True], [1, "1"],
                     [1, 0], [1, 1.01], [1, float("nan")], [1, float("inf")]):
            invalid.append({"neighbors": [[edge], []]})
        invalid.append({"neighbors": [[[1, .2], [1, .3]], []]})
        with patch.object(delivery, "sign") as sign, patch.object(time, "time_ns", return_value=NOW * 1_000_000):
            for fields in invalid:
                with self.subTest(fields=fields), self.assertRaises(ValueError):
                    self.graph.write_bytes(graph_bytes(**fields))
                    delivery.deliver(self.graph, self.key, self.public, self.output)
            self.graph.write_bytes(b'{"model":"hidden",' + graph_bytes()[1:])
            with self.assertRaises(ValueError):
                delivery.deliver(self.graph, self.key, self.public, self.output)
            sign.assert_not_called()
        self.assertFalse(self.output.exists())

    def test_invalid_store_is_never_served_even_on_conditional_get_or_head(self):
        result = delivery.deliver(self.graph, self.key, self.public, self.output)
        staged = Path(result["graph"])
        valid = json.loads(staged.read_bytes())
        broken = [
            dict(valid, formatVersion=True), dict(valid, signature="!"), dict(valid, signature=""),
            dict(valid, signature="A" * 4100), dict(valid, uid="secret"),
            dict(valid, graph=graph_bytes(consentGeneration=1).decode()),
            dict(valid, graph=graph_bytes(neighbors=[[[1, .5, "secret"]], []]).decode()),
            dict(valid, graph=graph_bytes(generatedAt=NOW - 100, expiresAt=NOW - 1).decode()),
        ]
        with self.local_server() as request:
            for index, value in enumerate(broken):
                staged.write_text(json.dumps(value))
                with self.subTest(index=index):
                    status, tag, body = request("*")
                    self.assertEqual((500, None), (status, tag))
                    self.assertNotIn(b"secret", body)
            staged.write_bytes(b'{"graph":"secret",' + json.dumps(valid).encode()[1:])
            self.assertEqual((500, None, b""), request(method="HEAD"))
            with staged.open("wb") as stream:
                stream.write(json.dumps(valid).encode())
                stream.truncate(delivery.MAX_ENVELOPE_BYTES + 1)
            self.assertEqual(500, request()[0])

    def test_private_graph_cannot_replace_the_public_snapshot(self):
        delivery.deliver(self.graph, self.key, self.public, self.output)
        before = (self.output / "graph.json").read_bytes()
        self.graph.write_bytes(graph_bytes(consentGeneration=2, signalVersion=1))
        with self.assertRaises(ValueError):
            delivery.deliver(self.graph, self.key, self.public, self.output)
        self.assertEqual(before, (self.output / "graph.json").read_bytes())

    def test_failed_atomic_replace_preserves_the_previous_complete_envelope(self):
        delivery.deliver(self.graph, self.key, self.public, self.output)
        old = (self.output / "graph.json").read_bytes()
        self.graph.write_bytes(graph_bytes(workKeys=["a", "new"]))
        with patch.object(delivery.os, "replace", side_effect=OSError("interrupted")):
            with self.assertRaises(OSError):
                delivery.deliver(self.graph, self.key, self.public, self.output)
        self.assertEqual(old, (self.output / "graph.json").read_bytes())
        self.assertEqual(["graph.json"], [p.name for p in self.output.iterdir()])

    def test_signing_uses_the_captured_bytes_even_if_worker_input_changes(self):
        original = self.graph.read_bytes()
        real_sign = delivery.sign
        def changing_input(snapshot, key):
            self.graph.write_bytes(graph_bytes(workKeys=["a", "changed"]))
            return real_sign(snapshot, key)
        with patch.object(delivery, "sign", side_effect=changing_input):
            result = delivery.deliver(self.graph, self.key, self.public, self.output)
        envelope = json.loads(Path(result["graph"]).read_bytes())
        self.assertEqual(original, envelope["graph"].encode())
        captured = self.directory / "captured.json"
        captured.write_bytes(envelope["graph"].encode())
        self.assertTrue(delivery.verify(captured, self.public, base64.b64decode(envelope["signature"])))

    def test_delivery_cannot_overwrite_the_raw_worker_input(self):
        original = self.graph.read_bytes()
        with self.assertRaisesRegex(ValueError, "separate output"):
            delivery.deliver(self.graph, self.key, self.public, self.graph.parent)
        self.assertEqual(original, self.graph.read_bytes())

    def test_rejects_a_tampered_graph_and_a_tampered_signature(self):
        signature = delivery.sign(self.graph, self.key)
        self.graph.write_bytes(graph_bytes(workKeys=["a", "c"]))
        self.assertFalse(delivery.verify(self.graph, self.public, signature))
        self.graph.write_bytes(graph_bytes())
        self.assertFalse(delivery.verify(self.graph, self.public, signature[:-8] + b"00000000"))

    def test_refuses_a_public_key_from_another_keypair(self):
        other = self.directory / "other.pem"
        other_public = self.directory / "other.pub.pem"
        subprocess.run([OPENSSL, "ecparam", "-name", "prime256v1", "-genkey", "-noout",
                        "-out", str(other)], check=True, capture_output=True)
        subprocess.run([OPENSSL, "ec", "-in", str(other), "-pubout",
                        "-out", str(other_public)], check=True, capture_output=True)
        with self.assertRaisesRegex(ValueError, "does not verify"):
            delivery.deliver(self.graph, self.key, other_public, self.output)
        self.assertFalse((self.output / "graph.json").exists())

    def test_rejects_invalid_graph_before_signing(self):
        self.graph.write_bytes(b"{}")
        with self.assertRaisesRegex(ValueError, "schemaVersion"):
            delivery.deliver(self.graph, self.key, self.public, self.output)
        self.assertFalse((self.output / "graph.json").exists())

    def test_rejects_oversized_graph_without_reading_it_into_the_store(self):
        self.graph.write_bytes(b"x" * (delivery.MAX_BYTES + 1))
        with self.assertRaisesRegex(ValueError, "8 MiB"):
            delivery.deliver(self.graph, self.key, self.public, self.output)


if __name__ == "__main__":
    unittest.main()
