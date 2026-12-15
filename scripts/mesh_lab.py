#!/usr/bin/env python3
"""Measure encoded bytes and simulate proximity discovery and relays entirely in memory.

  python3 -I scripts/mesh_lab.py [--seed 199] [--trials 10000]

Uses the checked-in manifest, synthetic encounters and a virtual clock. See docs/MESH-LAB.md.
"""
import argparse
from dataclasses import dataclass, replace
import heapq
import math
from pathlib import Path
import random
import struct

MANIFEST = Path(__file__).resolve().parents[1] / "android/app/src/test/resources/MANIFEST.tsv"
VERSION = 1
BEACON = struct.Struct("!BQ")  # version, rotating encounter nonce
BEACON_MS = 2000
HEADER = struct.Struct("!BBQIB")  # version, kind, message nonce, deadline (virtual ms), hops left
REFERENCE = struct.Struct("!32sH")  # full file SHA-256, one-based PDF page or zero for the book
BOOK, NEED, OFFER = 1, 2, 3
CHARGING, STUDY_SPACE = b"\x01", b"\x02"
MAX_BYTES = 64
MAX_HOPS = 3
DEADLINE_MS = 6000


def beacon(nonce, *, advertise=False):
    return BEACON.pack(VERSION, nonce) if advertise else b""


def discover(data, *, scan=False):
    if not scan or len(data) != BEACON.size:
        return None
    version, nonce = BEACON.unpack(data)
    return nonce if version == VERSION else None


def encounter(rng, *, advertise=False, scan_ms=0, loss=0.10):
    """First sighting during one scan window, with a random starting beacon phase."""
    data = beacon(4, advertise=advertise)
    if not data or scan_ms <= 0:
        return None
    first = int(rng.random() * BEACON_MS)
    for now in range(first, scan_ms, BEACON_MS):
        if rng.random() >= loss and discover(data, scan=True) is not None:
            return now
    return None


@dataclass(frozen=True)
class Note:
    kind: int
    nonce: int
    body: bytes
    hops: int = MAX_HOPS
    deadline_ms: int = DEADLINE_MS

    def __post_init__(self):
        if not (1 <= self.hops <= MAX_HOPS and 0 < self.deadline_ms <= DEADLINE_MS):
            raise ValueError("invalid hop or time budget")
        if self.kind == BOOK and len(self.body) == REFERENCE.size:
            return
        if self.kind in (NEED, OFFER) and self.body in (CHARGING, STUDY_SPACE):
            return
        raise ValueError("expected a book reference or a known resource code")

    def encode(self):
        return HEADER.pack(VERSION, self.kind, self.nonce, self.deadline_ms, self.hops) + self.body

    @classmethod
    def decode(cls, data):
        if not HEADER.size <= len(data) <= MAX_BYTES:
            raise ValueError("invalid note size")
        version, kind, nonce, deadline, hops = HEADER.unpack_from(data)
        if version != VERSION:
            raise ValueError("unknown note version")
        return cls(kind, nonce, data[HEADER.size:], hops, deadline)


def fixtures():
    algebra = "Core/06-Education-and-Books/OpenStax/Elementary-Algebra-2e.pdf"
    for row in MANIFEST.read_text(encoding="utf-8").splitlines():
        if row.startswith(algebra + "\t"):
            digest = bytes.fromhex(row.split("\t")[2])
            if len(digest) != 32:
                raise ValueError("expected a full SHA-256")
            return {
                "algebra p.12": Note(BOOK, 1, REFERENCE.pack(digest, 12)),
                "need charging": Note(NEED, 2, CHARGING),
                "offer study space": Note(OFFER, 3, STUDY_SPACE),
            }
    raise ValueError(f"missing manifest fixture: {algebra}")


# Directed contacts: node 0 is the sender, last node the reader. No route discovery.
DIRECT = ((1,), ())
ONE_RELAY = ((1,), (2,), ())
TWO_RELAYS = ((1,), (2,), (3,), ())
DIAMOND = ((1, 2), (3,), (3,), ())


def trial(note, contacts, rng, *, send=False, receive=False, relays=(), loss=0.10, min_ms=1000):
    """One pre-agreed exchange. Count every attempted edge, even if lost or redundant."""
    if not (send and receive):
        return None, 0, 0
    reader = len(contacts) - 1
    participants = {0, reader, *relays}
    events = [(0, 0, note.encode())]
    seen = set()
    arrival = None
    attempts = duplicates = 0
    while events:
        now, node, data = heapq.heappop(events)
        message = Note.decode(data)
        if now >= message.deadline_ms:
            continue
        key = (node, message.nonce)
        if key in seen:
            duplicates += 1
            continue
        seen.add(key)
        if node == reader:
            arrival = now
            continue
        if node != 0:
            if message.hops == 1:
                continue
            data = replace(message, hops=message.hops - 1).encode()
        for peer in contacts[node]:
            if peer not in participants:
                continue
            attempts += 1
            if rng.random() < loss:
                continue
            delay = min_ms + int(rng.random() * 1000)
            heapq.heappush(events, (now + delay, peer, data))
    return arrival, attempts, duplicates


def simulate(note, contacts, seed, trials, **options):
    rng = random.Random(seed)
    arrivals = []
    attempts = duplicates = 0
    for _ in range(trials):
        elapsed, sent, repeated = trial(note, contacts, rng, send=True, receive=True, **options)
        if elapsed is not None:
            arrivals.append(elapsed)
        attempts += sent
        duplicates += repeated
    arrivals.sort()

    def percentile(fraction):
        return arrivals[math.ceil(len(arrivals) * fraction) - 1] if arrivals else None

    return len(arrivals), attempts, duplicates, percentile(0.50), percentile(0.95)


def main(argv=None):
    parser = argparse.ArgumentParser(description="Run the offline Ark mesh simulation (no radios).")
    parser.add_argument("--seed", type=int, default=199)
    parser.add_argument("--trials", type=int, default=10000, help="independent exchanges per case")
    args = parser.parse_args(argv)
    if not 1 <= args.trials <= 100000:
        parser.error("--trials must be between 1 and 100000")

    notes = fixtures()
    print("Measured application bytes (no transport or authentication):")
    print(f"  discovery: {len(beacon(4, advertise=True))}")
    for name, note in notes.items():
        print(f"  {name}: {len(note.encode())}")

    print(f"\nSimulation: seed={args.seed}, trials/case={args.trials}")
    print(f"Discovery only: {BEACON_MS} ms interval, random phase, 10% loss")
    for window in (0, 500, 3000):
        rng = random.Random(args.seed)
        found = sum(encounter(rng, advertise=True, scan_ms=window) is not None for _ in range(args.trials))
        print(f"  scan {window} ms: {found} sightings")
    print(f"Pre-agreed contacts: expiry={DEADLINE_MS} ms, delay per hop, percentiles for deliveries only.")
    print("reference case    loss  delay ms   delivered  attempts  duplicates  p50   p95")
    for label, contacts, relays, loss, start in (
        ("direct", DIRECT, (), 0.10, 1000),
        ("one relay", ONE_RELAY, (1,), 0.10, 1000),
        ("two relays", TWO_RELAYS, (1, 2), 0.10, 1000),
        ("heavy loss", TWO_RELAYS, (1, 2), 0.30, 1000),
        ("slow", TWO_RELAYS, (1, 2), 0.10, 1500),
        ("diamond", DIAMOND, (1, 2), 0.10, 1000),
        ("relay opted out", ONE_RELAY, (), 0.10, 1000),
    ):
        result = simulate(notes["algebra p.12"], contacts, args.seed, args.trials,
                          relays=relays, loss=loss, min_ms=start)
        delivered, attempts, duplicates, p50, p95 = result
        print(f"{label:16} {loss:4.0%}  {start}-{start + 999}  {delivered:9}  {attempts:8}  "
              f"{duplicates:10}  {p50 or '-':>4}  {p95 or '-':>4}")

    print("\nSeparate planning estimates only; no hardware or range tested:")
    print("  At 1000 bit/s, assuming 32 added bytes and 36 s/hour per transmitter:")
    for name, note in notes.items():
        ms = (len(note.encode()) + 32) * 8
        print(f"    {name}: {ms} ms ideal airtime, at most {36000 // ms} attempts/hour")
    for mw in (100, 500):
        print(f"  At {mw} mW extra for 120 s: {mw * 120 / 3600:.2f} mWh")
    for span in (10, 30):
        hops = math.ceil(60 / span)
        print(f"  At {span} m/contact over 60 m: at least {hops} hops (limit {MAX_HOPS})")


if __name__ == "__main__":
    main()
