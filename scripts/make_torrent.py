#!/usr/bin/env python3
"""Create the release torrent: hybrid BitTorrent v1+v2 with BEP 47 pad files.

Every file starts on a piece boundary, so choosing one module downloads only that module
(a plain v1 torrent leaked partial neighbouring files in the prototype).

Install the pinned libtorrent wheel:
  uv venv --python 3.13 tools/lt-venv
  uv pip install --python tools/lt-venv/bin/python --require-hashes -r scripts/requirements-torrent.txt
Usage:
  tools/lt-venv/bin/python scripts/make_torrent.py PACK_DIR OUT.torrent [--piece-kib 512]
      (--release-key SHA256:FP | --test) [--tracker URL ...] [--web-seed URL ...] [--comment TEXT]
      [--creation-date UNIX_TS] [--from-meta META.json] [--write-meta META.json | --no-meta]
      [--ia-identifier ID --ia-verified]
PACK_DIR's folder name becomes the torrent's top-level folder. Hidden files (.DS_Store etc.) are skipped.
Writes torrent creation metadata JSON (<OUT>.json by default) and prints info-hashes and magnet URI.
An archive.org web seed (https://archive.org/download/<identifier>/) is refused for release torrents
unless --ia-identifier names that identifier and --ia-verified asserts that `scripts/ia_upload.py
--verify-only` passed for this pack and identifier (reserve first; see docs/publishing/DESKTOP-RELEASE.md).
--ia-identifier may come from --from-meta; --ia-verified never does and must be passed explicitly each time.
"""
import argparse, hashlib, json, os, re, sys, time

ap = argparse.ArgumentParser()
ap.add_argument("pack")
ap.add_argument("out")
ap.add_argument("--dry-run", action="store_true", help="Validate inputs and manifest without generating a torrent")
ap.add_argument("--piece-kib", type=int, default=None, help="piece size in KiB (power of two, 16–131072). Default 512 (or value from --from-meta)")
ap.add_argument("--tracker", action="append", default=[], help="tracker URL (repeatable; overrides --from-meta trackers if passed)")
ap.add_argument("--web-seed", action="append", default=[], help="BEP 19 URL; must end with / and serve the pack folder (overrides --from-meta web_seeds if passed)")
ap.add_argument("--comment", default=None, help="torrent comment (overrides --from-meta comment)")
ap.add_argument("--creation-date", type=int, default=None, help="Unix timestamp for deterministic creation (overrides --from-meta creation_date)")
ap.add_argument("--from-meta", metavar="PATH", help="load default torrent parameters from a saved .torrent.json metadata file")
ap.add_argument("--ia-identifier", metavar="ID", default=None, help="Internet Archive item identifier of the archive.org web seed; required for release torrents with such a seed (may come from --from-meta)")
ap.add_argument("--ia-verified", action="store_true", help="assert ia_upload.py --verify-only passed for this pack and --ia-identifier; required for release torrents with an archive.org web seed, never inherited from --from-meta")
mg = ap.add_mutually_exclusive_group()
mg.add_argument("--write-meta", metavar="PATH", help="metadata JSON output path (default: <out>.json)")
mg.add_argument("--no-meta", action="store_true", help="do not write a .torrent.json metadata file")
g = ap.add_mutually_exclusive_group()
g.add_argument("--release-key", metavar="SHA256:...", help="fingerprint of the real release key; refuses unless the pack is signed with it")
g.add_argument("--test", action="store_true", help="test torrent: skip the signing-key check")
a = ap.parse_args()

meta_in = {}
if a.from_meta:
    with open(a.from_meta, encoding="utf-8") as mf:
        meta_in = json.load(mf)

release_key = None if a.test else (a.release_key or meta_in.get("release_key"))
if not a.test and not release_key:
    ap.error("one of --release-key, --test, or --from-meta (with release_key) is required")

piece_kib = a.piece_kib if a.piece_kib is not None else meta_in.get("piece_kib", 512)
if (type(piece_kib) is not int or piece_kib < 16 or piece_kib > 128 * 1024
        or piece_kib & (piece_kib - 1)):
    ap.error("--piece-kib must be a power of two between 16 and 131072 KiB")
trackers = a.tracker if a.tracker else list(meta_in.get("trackers", []))
web_seeds = a.web_seed if a.web_seed else list(meta_in.get("web_seeds", []))
comment = a.comment if a.comment is not None else meta_in.get("comment", "")
creation_date = a.creation_date if a.creation_date is not None else int(meta_in.get("creation_date", int(time.time())))
ia_identifier = a.ia_identifier or meta_in.get("ia_identifier")
ia_verified = bool(a.ia_verified)  # explicit only: a previous torrent's verification does not cover this pack

# Web-seed guards run before any pack hashing (and before libtorrent is imported): a release torrent
# must never bake in an archive.org web seed whose item was not reserved and verified to be live/complete.
IA_IDENT_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{2,99}$")
ARCHIVE_SEED_RE = re.compile(r"^https?://archive\.org/download/([^/]+)/$")
archive_idents = []
for seed in web_seeds:
    if not isinstance(seed, str) or not seed.endswith("/"):
        sys.exit(f"REFUSED: --web-seed must end with /: {seed}")
    m = ARCHIVE_SEED_RE.match(seed)
    if m:
        if not IA_IDENT_RE.match(m.group(1)):
            sys.exit(f"REFUSED: invalid Internet Archive identifier in web seed: {seed}")
        archive_idents.append(m.group(1))
    elif "archive.org/download/" in seed:
        sys.exit(f"REFUSED: malformed archive.org web seed (want https://archive.org/download/<identifier>/): {seed}")
if ia_identifier and not IA_IDENT_RE.match(str(ia_identifier)):
    sys.exit(f"REFUSED: invalid --ia-identifier {ia_identifier!r} (3-100 chars of [A-Za-z0-9._-], not starting with '.', '_' or '-')")
if archive_idents:
    mismatched = [i for i in archive_idents if ia_identifier and i != ia_identifier]
    if mismatched:
        sys.exit(f"REFUSED: --ia-identifier {ia_identifier} does not match archive.org web seed identifier(s): {', '.join(sorted(set(archive_idents)))}")
    if a.test:
        if not ia_identifier:
            print("WARNING: test torrent with an archive.org web seed and no --ia-identifier; release torrents refuse this")
        elif not ia_verified:
            print("WARNING: test torrent with an archive.org web seed not marked --ia-verified; release torrents refuse this")
    elif not ia_identifier:
        sys.exit("REFUSED: archive.org web seed requires --ia-identifier (reserve it first with scripts/ia_upload.py --reserve-only, then pass the identifier here)")
    elif not ia_verified:
        sys.exit("REFUSED: archive.org web seed requires --ia-verified (run scripts/ia_upload.py --verify-only for this pack and identifier first; do not publish a torrent pointing at an unverified item)")
    else:
        print(f"IA web seed OK: identifier {ia_identifier} reserved and verified (--ia-identifier/--ia-verified)")
elif ia_identifier or ia_verified:
    print("WARNING: --ia-identifier/--ia-verified given but no archive.org web seed; they will be recorded in the metadata only")

import libtorrent as lt

pack = os.path.abspath(a.pack.rstrip("/"))
if not os.path.isdir(pack):
    sys.exit(f"not a directory: {pack}")

if release_key:
    # Guard against publishing a pack still signed with a throwaway test key.
    import subprocess, tempfile
    signers = os.path.join(pack, "KEYS", "allowed_signers")
    try:
        with open(signers, encoding="utf-8") as f:
            entries = [line.strip() for line in f if line.strip() and not line.lstrip().startswith("#")]
    except (OSError, UnicodeError) as e:
        sys.exit(f"REFUSED: cannot read allowed_signers: {e}")
    # Keep the fingerprint and signature checks tied to the same signer.
    # OpenSSH permits an optional options field with quoted spaces.
    entry = re.fullmatch(
        r'(\S+)\s+(?:(?:[^\s"]|"(?:[^"\\]|\\.)*")+\s+)?'
        r'(ssh-ed25519)\s+([A-Za-z0-9+/]+={0,2})(?:\s+.*)?',
        entries[0],
    ) if len(entries) == 1 else None
    if entry is None:
        sys.exit("REFUSED: allowed_signers must contain one valid Ed25519 signer")
    principal, key_type, key_blob = entry.groups()
    with tempfile.NamedTemporaryFile("w", suffix=".pub") as k:
        k.write(f"{key_type} {key_blob}\n")
        k.flush()
        result = subprocess.run(["ssh-keygen", "-lf", k.name], capture_output=True, text=True)
    fp = result.stdout.split() if result.returncode == 0 else []
    if len(fp) < 2 or fp[1] != release_key:
        sys.exit(f"REFUSED: pack is signed by {fp[1] if len(fp) > 1 else '?'}, not the release key {release_key}")
    with open(os.path.join(pack, "MANIFEST.tsv"), "rb") as m:
        v = subprocess.run(["ssh-keygen", "-Y", "verify", "-f", signers, "-I", principal, "-n", "estudely-ark",
                            "-s", os.path.join(pack, "MANIFEST.tsv.sig")], stdin=m, capture_output=True, text=True)
    if v.returncode != 0:
        sys.exit("REFUSED: MANIFEST.tsv.sig does not verify: " + (v.stderr or v.stdout).strip())
    print(f"release key OK: {release_key}; MANIFEST.tsv signature verifies")
ALLOWED_UNLISTED = {"MANIFEST.tsv", "MANIFEST.tsv.sig", "KEYS/allowed_signers"}
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")

def _sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()

def verify_pack_against_manifest(pack_dir, require_manifest):
    manifest_path = os.path.join(pack_dir, "MANIFEST.tsv")
    if not os.path.isfile(manifest_path):
        if require_manifest:
            sys.exit(f"REFUSED: missing {manifest_path}")
        return
    entries = {}
    seen_lower = set()
    errors = []
    with open(manifest_path, encoding="utf-8") as mf:
        for lineno, raw in enumerate(mf, 1):
            line = raw.rstrip("\r\n")
            if not line or line.startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) != 3:
                errors.append(f"MANIFEST.tsv:{lineno}: expected 3 tab-separated columns")
                continue
            rel, size_s, sha = parts
            if (not rel or rel.startswith("/") or "\\" in rel
                    or any(seg in ("", ".", "..") for seg in rel.split("/"))
                    or any(ord(c) < 32 for c in rel)):
                errors.append(f"MANIFEST.tsv:{lineno}: unsafe path {rel!r}")
                continue
            try:
                size = int(size_s)
                if size < 0:
                    raise ValueError
            except ValueError:
                errors.append(f"MANIFEST.tsv:{lineno}: invalid size {size_s!r}")
                continue
            if not SHA256_RE.fullmatch(sha):
                errors.append(f"MANIFEST.tsv:{lineno}: invalid sha256 {sha!r}")
                continue
            low = rel.casefold()
            if rel in entries or low in seen_lower:
                errors.append(f"MANIFEST.tsv:{lineno}: duplicate or case-colliding path {rel!r}")
                continue
            seen_lower.add(low)
            entries[rel] = (size, sha)
    if not entries and not errors:
        errors.append("MANIFEST.tsv contains no file entries")

    disk_files = set()
    for root, dirs, names in os.walk(pack_dir):
        kept_dirs = []
        for dname in sorted(dirs):
            if dname.startswith("."):
                continue
            full_d = os.path.join(root, dname)
            if os.path.islink(full_d):
                errors.append(f"symlink directory not allowed in pack: {os.path.relpath(full_d, pack_dir)}")
                continue
            kept_dirs.append(dname)
        dirs[:] = kept_dirs
        for fname in sorted(names):
            if fname.startswith(".") or fname.endswith((".aria2", ".part")):
                continue
            full = os.path.join(root, fname)
            rel = os.path.relpath(full, pack_dir).replace(os.sep, "/")
            if os.path.islink(full):
                errors.append(f"symlink not allowed in pack: {rel}")
                continue
            disk_files.add(rel)

    for rel in sorted(disk_files - set(entries) - ALLOWED_UNLISTED):
        errors.append(f"unlisted file on disk (not in MANIFEST.tsv): {rel}")

    for rel, (exp_size, exp_sha) in entries.items():
        if rel not in disk_files:
            errors.append(f"missing file from MANIFEST.tsv: {rel}")
            continue
        full = os.path.join(pack_dir, rel)
        actual_size = os.path.getsize(full)
        if actual_size != exp_size:
            errors.append(f"size mismatch {rel}: manifest {exp_size}, disk {actual_size}")
            continue
        actual_sha = _sha256_file(full)
        if actual_sha != exp_sha:
            errors.append(f"sha256 mismatch {rel}: manifest {exp_sha}, disk {actual_sha}")

    if errors:
        shown = errors[:20]
        extra = len(errors) - len(shown)
        msg = "REFUSED: pack files do not match MANIFEST.tsv:\n  " + "\n  ".join(shown)
        if extra:
            msg += f"\n  ... and {extra} more discrepancy(s)"
        sys.exit(msg)
    print(f"manifest disk check OK: {len(entries)} file(s) verified")

verify_pack_against_manifest(pack, bool(release_key))
if a.dry_run:
    print(f"Dry run: checked inputs for {pack}; no torrent or metadata written")
    sys.exit(0)

psize = piece_kib * 1024

skipped = 0
def want(path):
    global skipped
    name = os.path.basename(path)
    if name.startswith(".") or name.endswith((".aria2", ".part")):
        skipped += 1
        return False
    return True
# Sort the file list explicitly: discovery returns entries in filesystem
# traversal order, which need not be reproducible across machines or copies
# of the pack. Byte-sorted paths are the order in the published v1.0 torrent,
# so this keeps a rebuild from the saved metadata byte-identical instead of
# depending on the filesystem (or a future libtorrent) for the ordering.
entries = lt.list_files(pack, want)
entries.sort(key=lambda e: e.filename)
if not entries:
    sys.exit("no files")

# Default flags in libtorrent 2.x produce a hybrid v1+v2 torrent with pad files.
created_by = "Estudely Ark make_torrent.py (libtorrent %s)" % lt.__version__
ct = lt.create_torrent(entries, psize)
ct.set_creator(created_by)
ct.set_creation_date(creation_date)
if comment:
    ct.set_comment(comment)
for i, t in enumerate(trackers):
    ct.add_tracker(t, i)
for w in web_seeds:
    ct.add_url_seed(w)

t0 = time.time()
def progress(piece):
    if piece % 2000 == 0:
        print(f"  hashing piece {piece}/{ct.num_pieces()}", flush=True)
lt.set_piece_hashes(ct, os.path.dirname(pack), progress)
d = ct.generate()
# libtorrent names pad files ".pad/<size>", so two pads of the same size share a path.
# Transmission 4.1.4 rejects such torrents ("duplicate path"). Give each pad a unique name;
# pad contents are zeros either way, so piece hashes are unchanged.
for i, f in enumerate(d[b"info"].get(b"files", [])):
    if b"p" in f.get(b"attr", b""):
        f[b"path"] = [b".pad", b"%d" % i]
data = lt.bencode(d)
with open(a.out, "wb") as f:
    f.write(data)
torrent_sha256 = hashlib.sha256(data).hexdigest()

ti = lt.torrent_info(a.out)
ih = ti.info_hashes()
pads = sum(1 for i in range(ti.files().num_files()) if ti.files().file_flags(i) & lt.file_storage.flag_pad_file)
real = ti.files().num_files() - pads
magnet = lt.make_magnet_uri(ti)
print(f"wrote {a.out}: {real} files, {pads} pad files, {ti.num_pieces()} pieces of {psize // 1024} KiB, "
      f"{ti.total_size() / 1e9:.3f} GB incl. padding, torrent file {len(data) / 1e6:.2f} MB, {time.time() - t0:.0f} s"
      + (f", skipped {skipped} hidden/partial files" if skipped else ""))
print("sha256:", torrent_sha256)
print("v1 info-hash:", ih.v1)
print("v2 info-hash:", ih.v2)
print("magnet:", magnet)

if not a.no_meta:
    meta_out = a.write_meta or (a.out + ".json")
    meta = {
        "comment": comment,
        "created_by": created_by,
        "creation_date": creation_date,
        "ia_identifier": ia_identifier,
        "ia_verified": bool(ia_verified and archive_idents),
        "magnet": magnet,
        "num_pieces": ti.num_pieces(),
        "pack_name": os.path.basename(pack),
        "pad_files": pads,
        "piece_kib": piece_kib,
        "piece_length": psize,
        "real_files": real,
        "release_key": release_key,
        "torrent_name": os.path.basename(a.out),
        "torrent_sha256": torrent_sha256,
        "total_size_bytes": ti.total_size(),
        "trackers": trackers,
        "v1_info_hash": str(ih.v1),
        "v2_info_hash": str(ih.v2),
        "web_seeds": web_seeds,
    }
    with open(meta_out, "w", encoding="utf-8") as mf:
        mf.write(json.dumps(meta, indent=2, sort_keys=True) + "\n")
    print("wrote metadata:", meta_out)
