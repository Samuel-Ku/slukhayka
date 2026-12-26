#!/usr/bin/env python3
"""Serve exactly the signed public graph, for local activation/verification.

Binds to loopback by default and exposes only the signed /graph.json envelope:
no directory listing, no traversal, no other files. A temporary tunnel (or a
production static host) may put HTTPS in front of it; the model process never
runs this and never holds the signing key.
"""
import argparse
import hashlib
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

FILES = {"/graph.json": ("graph.json", "application/json")}


class Handler(BaseHTTPRequestHandler):
    store = Path(".")

    def do_HEAD(self):
        self._send(head=True)

    def do_GET(self):
        self._send(head=False)

    def _send(self, head):
        entry = FILES.get(self.path)
        if not entry:
            self.send_error(404)
            return
        name, content_type = entry
        try:
            body = (self.store / name).read_bytes()
        except OSError:
            self.send_error(404)
            return
        try:
            content = json.loads(body)["graph"].encode("utf-8")
        except (ValueError, KeyError, TypeError, AttributeError):
            self.send_error(500)
            return
        tag = f'W/"{hashlib.sha256(content).hexdigest()}"'
        validators = {value.strip() for value in self.headers.get("If-None-Match", "").split(",")}
        unchanged = bool(validators & {tag, tag[2:], "*"})
        self.send_response(304 if unchanged else 200)
        self.send_header("ETag", tag)
        self.send_header("Cache-Control", "no-store")
        if unchanged:
            self.end_headers()
            return
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        if not head:
            self.wfile.write(body)

    def log_message(self, *args):
        pass


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--store", required=True, type=Path)
    parser.add_argument("--bind", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8455)
    args = parser.parse_args()
    Handler.store = args.store
    ThreadingHTTPServer((args.bind, args.port), Handler).serve_forever()


if __name__ == "__main__":
    main()
