#!/usr/bin/env python3
"""Read-only public HTTPS/SSE probe. Never prints cookies, payloads or provider data."""
import argparse
import json
from pathlib import Path
import socket
import time
import urllib.error
import urllib.parse
import urllib.request


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        # Never forward the staging JWT cookie to a redirected destination.
        return None


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("origin", help="Verified staging HTTPS origin")
    parser.add_argument("--jwt-file", type=Path, help="Private mode600 file holding a staging test account JWT")
    parser.add_argument("--seconds", type=int, default=150)
    args = parser.parse_args()
    origin = urllib.parse.urlsplit(args.origin)
    if (origin.scheme != "https" or not origin.hostname or "staging" not in origin.hostname
            or origin.username or origin.password or origin.query or origin.fragment or origin.path not in {"", "/"}
            or origin.hostname.endswith((".trycloudflare.com", ".invalid"))):
        parser.error("Use a verified stable staging HTTPS origin.")
    if not 60 <= args.seconds <= 600:
        parser.error("Probe duration must be 60–600 seconds.")
    base = args.origin.rstrip("/")
    opener = urllib.request.build_opener(NoRedirect())
    socket.getaddrinfo(origin.hostname, 443)
    with opener.open(base + "/healthz", timeout=15) as response:
        if response.status != 200 or response.geturl() != base + "/healthz":
            raise RuntimeError("Unexpected ingress health response or redirect.")
    print("VERIFIED: DNS, trusted HTTPS handshake and ingress health route.")
    if not args.jwt_file:
        print("NOT TESTED: authenticated SSE; supply a staging test JWT file for streaming measurement.")
        return 0
    if args.jwt_file.stat().st_mode & 0o077:
        parser.error("JWT file must have mode600 or stricter.")
    token = args.jwt_file.read_text().strip()
    request = urllib.request.Request(base + "/api/conversations/stream", headers={"Cookie": "jwt=" + token})
    started = time.monotonic()
    heartbeats = []
    events = 0
    with opener.open(request, timeout=35) as response:
        content_type = response.headers.get("Content-Type", "")
        cache_control = response.headers.get("Cache-Control", "").lower()
        if not content_type.startswith("text/event-stream") or "no-store" not in cache_control:
            raise RuntimeError("Incorrect streaming response headers.")
        if response.headers.get("Content-Encoding"):
            raise RuntimeError("Unexpected SSE compression.")
        event = ""
        while time.monotonic() - started < args.seconds:
            line = response.readline()
            if not line:
                raise RuntimeError("Stream ended before the requested duration.")
            if line.startswith(b"event:"):
                event = line[6:].decode("utf-8").strip()
            elif line == b"\n":
                events += 1
                if event == "heartbeat":
                    heartbeats.append(round(time.monotonic() - started, 3))
                event = ""
    if len(heartbeats) < 2:
        raise RuntimeError("Insufficient progressive heartbeats.")
    print(json.dumps({"label": "VERIFIED", "http_stream_only": True, "browser_measured": False,
                      "seconds": round(time.monotonic() - started, 1), "frames": events,
                      "heartbeat_seconds": heartbeats}))
    print("NOT TESTED: browser rendering, reconnect reconciliation and recipient receipt.")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (OSError, RuntimeError, ValueError, urllib.error.URLError) as error:
        # Error strings can contain URLs/query data; emit only the bounded class.
        print("Public staging probe failed:", type(error).__name__)
        raise SystemExit(1)
