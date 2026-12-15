#!/bin/sh
# Keep every copy of the release torrent and the site magnet in sync with the
# committed torrent metadata.
#
#   scripts/sync_torrent.sh [--check | --dry-run] [META.json | TORRENT]
#
# META.json is the <name>.torrent.json written by make_torrent.py next to the
# torrent (release/<name>.torrent.json for a release). With no argument the
# sole release/*.torrent.json is used; with several, pass one explicitly.
# A .torrent argument uses its sibling <name>.torrent.json if present, else
# release/<name>.torrent.json.
#
# The metadata is the canonical record: torrent_sha256, the v1/v2 info-hashes
# and the magnet URI. A copy counts as good only if its SHA-256 matches the
# metadata and the info-hashes (SHA-1/SHA-256 of the bencoded info dict),
# trackers, web seeds, comment, creation date and piece length inside the
# torrent file itself also match the metadata. The magnet in the metadata
# must likewise carry those hashes, name, trackers and web seeds.
#
# Locations brought into sync (and verified afterwards):
#   release/<name>.torrent                              (build output, git-ignored)
#   android/app/src/main/assets/<name>.torrent          (tracked copy shipped in the app)
#   site/public/<name>.torrent                          (tracked copy the page links to)
#   the magnet href, torrent-file size and all three torrent hashes in site/public/index.html
# Copies are replaced atomically (temp file in the same directory, verified,
# then renamed) and only from a source copy that itself verifies against the
# metadata, so a stale or corrupt copy is never propagated. In a fresh clone
# the local release copy can be restored from a tracked copy by running sync.
# --check verifies everything and changes nothing.
set -eu
cd "$(dirname "$0")/.."
CHECK=0
ARG=""
while [ $# -gt 0 ]; do
  case "$1" in
    --check|--dry-run) CHECK=1 ;;
    -h|--help)
      echo "usage: scripts/sync_torrent.sh [--check | --dry-run] [META.json | TORRENT]" >&2
      exit 0 ;;
    --*) echo "unknown option: $1" >&2; exit 1 ;;
    *)
      if [ -n "$ARG" ]; then
        echo "usage: scripts/sync_torrent.sh [--check] [META.json | TORRENT]" >&2
        exit 1
      fi
      ARG=$1 ;;
  esac
  shift
done
if command -v python3 >/dev/null 2>&1; then
  PY=python3
else
  PY=python
fi
exec "$PY" -I -u - "$CHECK" "$ARG" <<'PYEOF'
import glob, hashlib, html, json, os, re, shutil, sys, urllib.parse

CHECK = sys.argv[1] == "1"
ARG = sys.argv[2]
INDEX = os.path.join("site", "public", "index.html")
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
V1_RE = re.compile(r"^[0-9a-f]{40}$")


def refuse(errors):
    print("REFUSED: torrent copies are not in sync:", file=sys.stderr)
    for e in errors:
        print("  " + e, file=sys.stderr)
    sys.exit(1)


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


# --- minimal bencode (stdlib only; captures the raw info-dict span) ---
def bdecode(buf, i):
    c = buf[i:i + 1]
    if c == b"i":
        j = buf.index(b"e", i)
        return int(buf[i + 1:j]), j + 1
    if c == b"l":
        i += 1
        out = []
        while buf[i:i + 1] != b"e":
            v, i = bdecode(buf, i)
            out.append(v)
        return out, i + 1
    if c == b"d":
        i += 1
        out = {}
        while buf[i:i + 1] != b"e":
            k, i = bdecode(buf, i)
            v, i = bdecode(buf, i)
            out[k] = v
        return out, i + 1
    j = buf.index(b":", i)
    n = int(buf[i:j])
    if n < 0 or j + 1 + n > len(buf):
        raise ValueError("string overruns file at offset %d" % i)
    return buf[j + 1:j + 1 + n], j + 1 + n


def parse_torrent(data):
    if data[:1] != b"d":
        raise ValueError("top level is not a dict")
    i = 1
    top = {}
    info_raw = None
    while data[i:i + 1] != b"e":
        k, i = bdecode(data, i)
        start = i
        v, i = bdecode(data, i)
        if k == b"info":
            info_raw = data[start:i]
        top[k] = v
    if i + 1 != len(data):
        raise ValueError("trailing bytes after top-level dict")
    if info_raw is None:
        raise ValueError("no info dict")
    return top, info_raw


def text(v):
    return v.decode("utf-8", "surrogateescape") if isinstance(v, bytes) else v


def flat(v):
    # announce-list is a list of tiers; url-list may be one string or a list.
    if v is None:
        return []
    if isinstance(v, bytes):
        return [text(v)]
    out = []
    for item in v:
        if isinstance(item, list):
            out.extend(text(x) for x in item)
        else:
            out.append(text(item))
    return out


# --- metadata ---
def load_meta():
    errors = []
    if ARG.endswith(".torrent.json"):
        meta_path = ARG
        torrent_arg = None
    elif ARG.endswith(".torrent"):
        torrent_arg = ARG
        meta_path = None
        for cand in (ARG + ".json", os.path.join("release", os.path.basename(ARG) + ".json")):
            if os.path.isfile(cand):
                meta_path = cand
                break
        if meta_path is None:
            refuse(["no metadata for %s: pass its .torrent.json (make_torrent.py writes one "
                    "next to the torrent) or keep release/%s.json"
                    % (ARG, os.path.basename(ARG))])
    elif ARG:
        refuse(["argument must be a .torrent.json or .torrent path: %s" % ARG])
    else:
        torrent_arg = None
        found = sorted(glob.glob(os.path.join("release", "*.torrent.json")))
        if len(found) != 1:
            refuse(["expected exactly one release/*.torrent.json, found %d%s; "
                    "pass the metadata path explicitly"
                    % (len(found), (": " + ", ".join(found)) if found else "")])
        meta_path = found[0]
    if os.path.islink(meta_path) or not os.path.isfile(meta_path):
        refuse(["metadata not found (or is a symlink): %s" % meta_path])
    try:
        with open(meta_path, encoding="utf-8") as fh:
            meta = json.load(fh)
    except (OSError, ValueError) as e:
        refuse(["cannot read metadata %s: %s" % (meta_path, e)])
    if not isinstance(meta, dict):
        refuse(["metadata %s is not a JSON object" % meta_path])
    for field in ("torrent_name", "torrent_sha256", "v1_info_hash", "v2_info_hash", "magnet"):
        if field not in meta:
            errors.append("metadata %s: missing %s" % (meta_path, field))
    if errors:
        refuse(errors)
    name = meta["torrent_name"]
    if (not isinstance(name, str) or not name.endswith(".torrent") or len(name) <= 8
            or os.path.basename(name) != name or "\\" in name
            or any(ord(c) < 32 for c in name)):
        errors.append("metadata torrent_name is not a bare .torrent filename: %r" % (name,))
    for field, rx in (("torrent_sha256", SHA256_RE), ("v1_info_hash", V1_RE), ("v2_info_hash", SHA256_RE)):
        if not isinstance(meta[field], str) or not rx.fullmatch(meta[field]):
            errors.append("metadata %s is not a valid hash: %r" % (field, meta[field]))
    for field in ("trackers", "web_seeds"):
        if field in meta and (not isinstance(meta[field], list)
                              or not all(isinstance(x, str) for x in meta[field])):
            errors.append("metadata %s must be a list of strings" % field)
    for field in ("comment", "created_by", "pack_name"):
        if field in meta and not isinstance(meta[field], str):
            errors.append("metadata %s must be a string" % field)
    for field in ("piece_length", "creation_date"):
        if field in meta and (not isinstance(meta[field], int) or isinstance(meta[field], bool)
                              or meta[field] < 0):
            errors.append("metadata %s must be a non-negative integer" % field)
    if errors:
        refuse(errors)
    # The magnet must agree with the rest of the metadata before it is trusted
    # as the value to publish on the site.
    stem = name[:-len(".torrent")]
    expected_name = meta.get("pack_name") or stem
    magnet = meta["magnet"]
    if not isinstance(magnet, str) or not magnet.startswith("magnet:?"):
        refuse(["metadata magnet is not a magnet URI"])
    q = urllib.parse.parse_qs(magnet[len("magnet:?"):])
    if ("urn:btih:" + meta["v1_info_hash"]) not in q.get("xt", []):
        errors.append("metadata magnet does not carry the v1 info-hash")
    if ("urn:btmh:1220" + meta["v2_info_hash"]) not in q.get("xt", []):
        errors.append("metadata magnet does not carry the v2 info-hash (1220 + v2)")
    if q.get("dn", [None])[0] != expected_name:
        errors.append("metadata magnet dn=%r, expected the torrent name %r"
                      % (q.get("dn", [None])[0], expected_name))
    if "trackers" in meta and q.get("tr", []) != meta["trackers"]:
        errors.append("metadata magnet trackers do not match metadata trackers")
    if "web_seeds" in meta and q.get("ws", []) != meta["web_seeds"]:
        errors.append("metadata magnet web seeds do not match metadata web_seeds")
    if errors:
        refuse(errors)
    return meta, meta_path, torrent_arg, expected_name


meta, meta_path, torrent_arg, expected_name = load_meta()
torrent_name = meta["torrent_name"]
destinations = [
    os.path.join("release", torrent_name),
    os.path.join("android", "app", "src", "main", "assets", torrent_name),
    os.path.join("site", "public", torrent_name),
]
candidates = []
for cand in ([torrent_arg] if torrent_arg else []) + destinations + \
        [os.path.join(os.path.dirname(os.path.abspath(meta_path)), torrent_name)]:
    cand = os.path.abspath(cand)
    if cand not in candidates:
        candidates.append(cand)


def verify_torrent(path):
    """Errors if path is not exactly the torrent the metadata describes."""
    errors = []
    if os.path.islink(path):
        return ["%s is a symlink" % path]
    if not os.path.isfile(path):
        return ["%s is missing" % path]
    actual = sha256_file(path)
    if actual != meta["torrent_sha256"]:
        errors.append("%s sha256 is %s, metadata says %s" % (path, actual, meta["torrent_sha256"]))
    try:
        with open(path, "rb") as fh:
            top, info_raw = parse_torrent(fh.read())
    except (OSError, ValueError, IndexError) as e:
        errors.append("%s is not a parseable torrent: %s" % (path, e))
        return errors
    info = top[b"info"]
    if hashlib.sha1(info_raw).hexdigest() != meta["v1_info_hash"]:
        errors.append("%s v1 info-hash does not match the metadata" % path)
    if hashlib.sha256(info_raw).hexdigest() != meta["v2_info_hash"]:
        errors.append("%s v2 info-hash does not match the metadata" % path)
    if text(info.get(b"name")) != expected_name:
        errors.append("%s info name is %r, expected %r" % (path, text(info.get(b"name")), expected_name))
    if "piece_length" in meta and info.get(b"piece length") != meta["piece_length"]:
        errors.append("%s piece length does not match the metadata" % path)
    if "trackers" in meta:
        torrent_trackers = flat(top.get(b"announce-list")) or flat(top.get(b"announce"))
        if torrent_trackers != meta["trackers"]:
            errors.append("%s trackers do not match the metadata" % path)
    if "web_seeds" in meta and flat(top.get(b"url-list")) != meta["web_seeds"]:
        errors.append("%s web seeds do not match the metadata" % path)
    if "comment" in meta and text(top.get(b"comment", b"")) != meta["comment"]:
        errors.append("%s comment does not match the metadata" % path)
    if "created_by" in meta and text(top.get(b"created by", b"")) != meta["created_by"]:
        errors.append("%s created-by does not match the metadata" % path)
    if "creation_date" in meta and top.get(b"creation date") != meta["creation_date"]:
        errors.append("%s creation date does not match the metadata" % path)
    return errors


source = None
source_errors = []
for cand in candidates:
    errs = verify_torrent(cand)
    if errs:
        source_errors.append((cand, errs))
    elif source is None:
        source = cand
if source is None:
    problems = ["no copy of %s verifies against %s:" % (torrent_name, meta_path)]
    for cand, errs in source_errors:
        problems.extend("  " + e for e in errs)
    refuse(problems)


def size_label(n):
    if n >= 1000000:
        return "%.1f MB" % (n / 1e6)
    if n >= 1000:
        return "%.1f kB" % (n / 1e3)
    return "%d B" % n


torrent_size = os.path.getsize(source)
size_text = size_label(torrent_size)
torrent_href_re = re.compile(r'href="(/[^"]+\.torrent)" download>([^<]*)</a>')
size_re = re.compile(r"^Torrent file · (.+)$")
hash_fields = {
    key: re.compile(r'(<code data-hash="' + key + r'">)([^<]*)(</code>)')
    for key in ("torrent_sha256", "v1_info_hash", "v2_info_hash")
}


def index_problems(text, check_values=True):
    problems = []
    magnets = re.findall(r'href="(magnet:[^"]*)"', text)
    if len(magnets) != 1:
        problems.append("%s: expected exactly one magnet href, found %d" % (INDEX, len(magnets)))
    elif check_values and html.unescape(magnets[0]) != meta["magnet"]:
        problems.append("%s: magnet href does not match the metadata magnet" % INDEX)
    matching = [body for href, body in torrent_href_re.findall(text)
                if href.lstrip("/") == torrent_name]
    if len(matching) != 1:
        problems.append("%s: expected exactly one download link to /%s, found %d"
                        % (INDEX, torrent_name, len(matching)))
    else:
        m = size_re.match(matching[0].strip())
        if not m:
            problems.append("%s: torrent download link text is %r, expected "
                            "'Torrent file · %s'" % (INDEX, matching[0], size_text))
        elif check_values and m.group(1) != size_text:
            problems.append("%s: torrent download link says %s, the torrent file is %s"
                            % (INDEX, m.group(1), size_text))
    for key, pattern in hash_fields.items():
        matches = pattern.findall(text)
        if len(matches) != 1:
            problems.append("%s: expected one %s field, found %d" % (INDEX, key, len(matches)))
        elif check_values and matches[0][1] != meta[key]:
            problems.append("%s: %s does not match the torrent metadata" % (INDEX, key))
    if meta.get("release_key") and re.findall(r'<span id="fingerprint">([^<]*)</span>', text) != [meta["release_key"]]:
        problems.append("%s: check the published release key fingerprint against the metadata" % INDEX)
    return problems


def read_index():
    if os.path.islink(INDEX) or not os.path.isfile(INDEX):
        refuse(["%s is missing (or is a symlink)" % INDEX])
    try:
        with open(INDEX, encoding="utf-8") as fh:
            return fh.read()
    except (OSError, UnicodeDecodeError) as e:
        refuse(["cannot read %s: %s" % (INDEX, e)])


if CHECK:
    problems = []
    for dest in destinations:
        errs = verify_torrent(dest)
        if errs:
            problems.extend(errs)
        else:
            print("OK %s (sha256 %s...)" % (dest, meta["torrent_sha256"][:12]))
    problems.extend(index_problems(read_index()))
    if problems:
        refuse(problems)
    print("sync_torrent.sh --check OK: all copies of %s and the magnet and hashes in %s "
          "match %s" % (torrent_name, INDEX, meta_path))
    sys.exit(0)

# --- sync: validate the page and destinations before changing anything ---
text_before = read_index()
# Allow values that sync will replace. Refuse unexpected markup or a different signing key.
problems = index_problems(text_before, check_values=False)
if problems:
    refuse(problems)
for dest in destinations:
    if os.path.isdir(dest) and not os.path.islink(dest):
        refuse(["destination is a directory: %s" % dest])
    parent = os.path.dirname(os.path.abspath(dest))
    if os.path.exists(parent) and not os.path.isdir(parent):
        refuse(["destination directory is not a directory: %s" % parent])


def copy_atomic(src, dest):
    dest = os.path.abspath(dest)
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    tmp = dest + ".tmp.%d" % os.getpid()
    try:
        shutil.copyfile(src, tmp)
        os.chmod(tmp, 0o644)
        errs = verify_torrent(tmp)
        if errs:
            refuse(["copy to %s failed verification: %s" % (dest, "; ".join(errs))])
        os.replace(tmp, dest)
    finally:
        if os.path.lexists(tmp):
            os.unlink(tmp)


for dest in destinations:
    dest_abs = os.path.abspath(dest)
    if dest_abs == source:
        print("verified %s (canonical source)" % dest)
    elif not verify_torrent(dest_abs):
        print("verified %s (already in sync)" % dest)
    else:
        copy_atomic(source, dest)
        print("copied %s -> %s" % (os.path.relpath(source), dest))

escaped_magnet = html.escape(meta["magnet"], quote=True)
text_after, n = re.subn(r'href="magnet:[^"]*"',
                        lambda m: 'href="%s"' % escaped_magnet, text_before)
if n != 1:
    refuse(["%s: magnet href changed while syncing" % INDEX])
text_after, n = re.subn(
    r'(href="/%s" download>Torrent file · )[^<]*(</a>)' % re.escape(torrent_name),
    r"\g<1>%s\g<2>" % size_text, text_after)
if n != 1:
    refuse(["%s: torrent download link changed while syncing" % INDEX])
for key, pattern in hash_fields.items():
    text_after = pattern.sub(r"\g<1>" + meta[key] + r"\g<3>", text_after)
if text_after != text_before:
    tmp = os.path.abspath(INDEX) + ".tmp.%d" % os.getpid()
    try:
        with open(tmp, "w", encoding="utf-8", newline="") as fh:
            fh.write(text_after)
            fh.flush()
            os.fsync(fh.fileno())
        os.chmod(tmp, os.stat(INDEX).st_mode & 0o777)
        os.replace(tmp, INDEX)
    finally:
        if os.path.lexists(tmp):
            os.unlink(tmp)
    print("updated magnet, torrent size and hashes in %s" % INDEX)
else:
    print("verified %s (magnet and hashes already in sync)" % INDEX)

problems = []
for dest in destinations:
    problems.extend(verify_torrent(dest))
problems.extend(index_problems(read_index()))
if problems:
    refuse(problems)
print("synced %s to all locations; all copies and %s verified against %s"
      % (torrent_name, INDEX, meta_path))
PYEOF
