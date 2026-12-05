#!/usr/bin/env python3
"""Lamboorg to-do sync server for your own machine (Python 3, no dependencies).

Stores the already-encrypted sync file; it can't read your to-dos.

    LAMBOORG_TOKEN=some-long-random-string python3 lamboorg_sync_server.py --port 8787 --dir ~/.local/share/lamboorg-sync

In the app: Settings -> To-do sync -> Server, URL http://<this-machine>:8787/tasks (plain http
only works inside your home network or Tailscale; put it behind https for anything else).
"""
import argparse
import hashlib
import hmac
import os
import re
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

MAX_BYTES = 5 * 1024 * 1024
NAME = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
LOCK = threading.Lock()


def make_handler(data_dir, token):
    class Handler(BaseHTTPRequestHandler):
        server_version = "lamboorg-sync/1"

        def _path(self):
            name = self.path.split("?", 1)[0].lstrip("/") or "tasks"
            if not NAME.match(name):
                return None
            return os.path.join(data_dir, name + ".lmb")

        def _authorized(self):
            got = self.headers.get("Authorization", "")
            return hmac.compare_digest(got.encode(), ("Bearer " + token).encode())

        def _send(self, code, body=b"", etag=None):
            self.send_response(code)
            self.send_header("Content-Type", "application/octet-stream")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            if etag:
                self.send_header("ETag", etag)
            self.end_headers()
            self.wfile.write(body)

        @staticmethod
        def _etag(data):
            return '"' + hashlib.sha256(data).hexdigest()[:32] + '"'

        def do_GET(self):
            if not self._authorized():
                return self._send(401, b"unauthorized")
            path = self._path()
            if path is None:
                return self._send(400, b"bad name")
            with LOCK:
                if not os.path.exists(path):
                    return self._send(404, b"not found")
                with open(path, "rb") as f:
                    data = f.read()
            self._send(200, data, self._etag(data))

        def do_PUT(self):
            if not self._authorized():
                return self._send(401, b"unauthorized")
            path = self._path()
            if path is None:
                return self._send(400, b"bad name")
            length = int(self.headers.get("Content-Length", "0") or 0)
            if length <= 0 or length > MAX_BYTES:
                return self._send(413, b"bad size")
            body = self.rfile.read(length)
            with LOCK:
                current = None
                if os.path.exists(path):
                    with open(path, "rb") as f:
                        current = self._etag(f.read())
                if self.headers.get("If-None-Match") == "*" and current is not None:
                    return self._send(412, b"exists")
                if_match = self.headers.get("If-Match")
                if if_match and if_match != current:
                    return self._send(412, b"changed")
                tmp = path + ".tmp"
                with open(tmp, "wb") as f:
                    f.write(body)
                    f.flush()
                    os.fsync(f.fileno())
                os.replace(tmp, path)
            self._send(204, b"", self._etag(body))

        def log_message(self, fmt, *args):
            pass

    return Handler


def main():
    ap = argparse.ArgumentParser(description="Lamboorg to-do sync server")
    ap.add_argument("--port", type=int, default=8787)
    ap.add_argument("--bind", default="0.0.0.0")
    ap.add_argument("--dir", default=os.path.expanduser("~/.local/share/lamboorg-sync"))
    args = ap.parse_args()
    token = os.environ.get("LAMBOORG_TOKEN", "")
    if len(token) < 16:
        raise SystemExit("Set LAMBOORG_TOKEN to a random string of at least 16 characters")
    os.makedirs(args.dir, exist_ok=True)
    httpd = ThreadingHTTPServer((args.bind, args.port), make_handler(args.dir, token))
    print(f"Lamboorg sync server on {args.bind}:{args.port}, storing in {args.dir}")
    httpd.serve_forever()


if __name__ == "__main__":
    main()
