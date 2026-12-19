"""Kleiner Nachbau der drei GitHub-Aufrufe, die der Sync braucht - nur für Tests.

    python tests/fake_github.py 8765      (für den Emulator-Test der Android-App)
"""

import base64
import hashlib
import json
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

TOKEN = "test-token"


class FakeGitHub(ThreadingHTTPServer):
    def __init__(self, port=0, host="127.0.0.1"):
        super().__init__((host, port), Handler)
        self.files: dict[str, bytes] = {}
        self.private = True
        self.exists = True
        self.puts = 0
        self.conflicts = 0   # so viele PUTs mit 409 ablehnen

    @property
    def url(self):
        return f"http://127.0.0.1:{self.server_address[1]}"

    def data(self, name):
        return json.loads(self.files[name])


def sha(data: bytes) -> str:
    return hashlib.sha1(b"blob %d\0" % len(data) + data).hexdigest()


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def reply(self, code, body):
        data = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def handle_any(self):
        srv = self.server
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        if self.path.startswith("/_test/"):   # Zugriff des Testskripts auf die Dateien
            name = self.path[7:]
            if self.command == "PUT":
                srv.files[name] = body
                return self.reply(200, {})
            return self.reply(200, {k: json.loads(v) for k, v in srv.files.items()})
        if self.headers.get("Authorization") != f"Bearer {TOKEN}":
            return self.reply(401, {"message": "Bad credentials"})
        if self.path == "/user":
            return self.reply(200, {"login": "tester"})
        base = "/repos/tester/pomodoro-sync"
        if not srv.exists or not self.path.startswith(base):
            return self.reply(404, {"message": "Not Found"})
        rest = self.path[len(base):]
        if rest == "":
            return self.reply(200, {"private": srv.private})
        name = rest[len("/contents/"):]
        if self.command == "GET" and name == "":
            if not srv.files:
                return self.reply(404, {"message": "This repository is empty."})
            return self.reply(200, [{"name": n, "sha": sha(d)} for n, d in srv.files.items()])
        if self.command == "GET":
            if name not in srv.files:
                return self.reply(404, {"message": "Not Found"})
            return self.reply(200, srv.files[name])
        req = json.loads(body)
        if srv.conflicts:
            srv.conflicts -= 1
            return self.reply(409, {"message": "conflict"})
        if name in srv.files and req.get("sha") != sha(srv.files[name]):
            return self.reply(409 if req.get("sha") else 422, {"message": "sha"})
        srv.files[name] = base64.b64decode(req["content"])
        srv.puts += 1
        return self.reply(200, {})

    do_GET = do_PUT = handle_any


if __name__ == "__main__":
    FakeGitHub(int(sys.argv[1]), "0.0.0.0").serve_forever()
