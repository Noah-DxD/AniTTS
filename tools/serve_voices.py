"""Serve a published voice folder on loopback for tests, with resumable downloads and optional faults.

Faults are read from <folder>/../faults.json before every request, so a test can change them:
{"cut": 100000}      close each response after this many body bytes
{"corrupt": "module-4"}  flip one byte in files whose path contains this text
{"status": 503}      answer everything with this status
{"delay": 0.05}      pause between 64 KiB blocks
"""
import argparse
import json
import re
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path


def handler(root, faults):
    class Voices(BaseHTTPRequestHandler):
        def do_GET(self):
            try:
                fault = json.loads(faults.read_text()) if faults.is_file() else {}
            except ValueError:
                fault = {}
            file = (root / self.path.lstrip("/")).resolve()
            if fault.get("status") or not file.is_relative_to(root) or not file.is_file():
                return self.head(fault.get("status") or 404, 0)
            data = file.read_bytes()
            if fault.get("corrupt") and fault["corrupt"] in self.path:
                data = data[:-20] + bytes([data[-20] ^ 1]) + data[-19:]
            match = re.fullmatch(r"bytes=(\d+)-", self.headers.get("Range", ""))
            start = int(match[1]) if match else 0
            if match and start >= len(data):
                return self.head(416, 0)
            self.head(206 if match else 200, len(data) - start,
                      f"bytes {start}-{len(data) - 1}/{len(data)}" if match else None)
            body = data[start:][:fault.get("cut")]
            for at in range(0, len(body), 65536):
                self.wfile.write(body[at:at + 65536])
                time.sleep(fault.get("delay", 0))
            self.close_connection = True

        def head(self, status, length, content_range=None):
            self.send_response(status)
            self.send_header("Content-Length", str(length))
            if content_range:
                self.send_header("Content-Range", content_range)
            self.send_header("Connection", "close")
            self.end_headers()

    return Voices


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--port", type=int, default=8765)
    options = parser.parse_args()
    folder = options.folder.resolve()
    server = ThreadingHTTPServer(("127.0.0.1", options.port), handler(folder, folder.parent / "faults.json"))
    print(f"http://127.0.0.1:{options.port}/catalog.json", flush=True)
    server.serve_forever()
