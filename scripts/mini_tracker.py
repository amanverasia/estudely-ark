#!/usr/bin/env python3
"""Minimal BitTorrent HTTP tracker for LOCAL TESTS ONLY (binds 127.0.0.1).

Usage: python3 -I scripts/mini_tracker.py [port]     announce URL: http://127.0.0.1:<port>/announce
Keeps peers in memory, returns compact IPv4 peer lists. Not for public use.
"""
import argparse, socket, struct, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import unquote_to_bytes

PEERS = {}  # info_hash -> {(ip, port): last_seen}
PEERS_LOCK = threading.Lock()
PEER_TTL = 120


def peer_port(value):
    digits = value.lstrip(b"0")
    if 1 <= len(digits) <= 5 and digits.isdigit() and int(digits) <= 65535:
        return int(digits)
    raise ValueError("port must be an integer from 1 to 65535")


def announce(info_hash, peer, stopped):
    with PEERS_LOCK:
        now = time.monotonic()
        for key, peers in list(PEERS.items()):
            for address, last_seen in list(peers.items()):
                if now - last_seen >= PEER_TTL:
                    del peers[address]
            if not peers:
                del PEERS[key]
        if stopped:
            peers = PEERS.get(info_hash, {})
            peers.pop(peer, None)
            if not peers:
                PEERS.pop(info_hash, None)
        else:
            peers = PEERS.setdefault(info_hash, {})
            peers[peer] = now
        return [address for address in peers if address != peer]


def bencode(x):
    if isinstance(x, int):
        return b"i%de" % x
    if isinstance(x, bytes):
        return b"%d:%s" % (len(x), x)
    if isinstance(x, str):
        return bencode(x.encode())
    if isinstance(x, dict):
        return b"d" + b"".join(bencode(k) + bencode(v) for k, v in sorted(x.items())) + b"e"
    raise TypeError(type(x))


class H(BaseHTTPRequestHandler):
    def do_GET(self):
        if not self.path.startswith("/announce"):
            self.send_error(404); return
        raw = self.path.split("?", 1)[1] if "?" in self.path else ""
        q = {}
        for part in raw.split("&"):
            if "=" in part:
                k, v = part.split("=", 1)
                q[k] = unquote_to_bytes(v)
        ih = q.get("info_hash")
        try:
            port = peer_port(q.get("port", b""))
            if not ih or len(ih) != 20:
                raise ValueError("bad info_hash")
            me = (self.client_address[0], port)
            event = q.get("event", b"")
            live = announce(ih, me, event == b"stopped")
            compact = b"".join(socket.inet_aton(ip) + struct.pack(">H", pt) for ip, pt in live)
            body = bencode({"interval": 10, "min interval": 5, "peers": compact})
            print(f"announce {ih.hex()[:8]} from {me} event={event!r} -> {len(live)} peers", flush=True)
        except ValueError as e:
            body = bencode({"failure reason": str(e)})
        self.send_response(200)
        self.send_header("Content-Type", "text/plain")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *a):
        pass


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Run the local BitTorrent test tracker.")
    parser.add_argument("port", nargs="?", type=int, default=6969, help="listen port (default: 6969)")
    args = parser.parse_args()
    if not 0 <= args.port <= 65535:
        parser.error("listen port must be from 0 to 65535")
    ThreadingHTTPServer(("127.0.0.1", args.port), H).serve_forever()
