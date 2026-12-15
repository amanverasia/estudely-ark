#!/bin/sh
# Download everything for a v1 release build into release/downloads (resumable; re-run after a stop).
#   scripts/fetch_release.sh [--dry-run]
# Reuses prototype downloads by hardlink. Skips files already present at the expected size.
# Sharing an inode is only safe because repairs below break the link before rewriting:
# checksum mismatches unlink (other links keep their bytes) and anything aria2/curl will
# resume or overwrite is first replaced copy-on-write with its own inode.
set -u
cd "$(dirname "$0")/.." || exit 1
D=release/downloads
usage() { echo "usage: scripts/fetch_release.sh [--dry-run]  (dry run validates download inputs offline)"; }
case "$#:${1:-}" in
  0:) ;;
  1:-h|1:--help) usage; exit 0 ;;
  1:--dry-run)
    python3 -I scripts/make_release_urls.py --dry-run release/aria2-input.txt || exit 1
    scripts/fetch_mapviewer.sh --dry-run "$D" || exit 1
    exec python3 -I scripts/fetch_release_map.py --dry-run "$D" ;;
  *) usage >&2; exit 1 ;;
esac
mkdir -p "$D"
# Never fetch into a built pack: if the downloads dir is (or is inside) a folder holding
# MANIFEST.tsv, downloading there could rewrite inodes a signed pack shares by hardlink.
_repo_root=$(pwd -P)
_d=$(cd "$D" && pwd -P)
while :; do
  if [ -f "$_d/MANIFEST.tsv" ]; then
    echo "REFUSED: $D resolves inside a built pack (found $_d/MANIFEST.tsv); refusing to fetch into a pack directory" >&2
    exit 1
  fi
  [ "$_d" = "$_repo_root" ] && break
  [ "$_d" = / ] && break
  _d=$(dirname "$_d")
done
unset _repo_root _d
python3 -I scripts/make_release_urls.py release/aria2-input.txt || exit 1

# Drop entries whose file is already complete (no .aria2, matching size, and matching SHA-256 when known).
python3 -I - "$D" release/aria2-input.txt <<'EOF' || exit 1
import hashlib, os, shutil, stat, sys, tempfile

d, inp = sys.argv[1], sys.argv[2]
meta = {}
for line in open(inp + ".sizes.tsv", encoding="utf-8"):
    parts = line.rstrip("\n").split("\t")
    if len(parts) >= 3:
        meta[parts[0]] = (parts[1], parts[2])
    elif len(parts) == 2:
        meta[parts[0]] = (parts[1], "")

def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()

def break_link(path):
    """Copy-on-write: if path shares its inode (prototype reuse, a built pack), replace it
    with its own copy (temp file + rename) so an in-place rewrite cannot mutate the others."""
    try:
        st = os.stat(path)
    except OSError:
        return False
    if st.st_nlink <= 1:
        return False
    fd, tmp = tempfile.mkstemp(prefix=".cow-", dir=os.path.dirname(path) or ".")
    try:
        with os.fdopen(fd, "wb") as out, open(path, "rb") as fh:
            shutil.copyfileobj(fh, out)
        os.chmod(tmp, stat.S_IMODE(st.st_mode))
        os.replace(tmp, path)
    except BaseException:
        try:
            os.unlink(tmp)
        except OSError:
            pass
        raise
    return True

blocks, cur = [], []
for line in open(inp, encoding="utf-8"):
    if not line.startswith(" ") and cur:
        blocks.append(cur); cur = []
    cur.append(line)
if cur: blocks.append(cur)
keep = []
verified = 0
unverifiable = 0
broke = 0
for b in blocks:
    rel = [l.split("=", 1)[1].strip() for l in b if l.strip().startswith("out=")][0]
    exp_size, exp_sha = meta.get(rel, ("", ""))
    p = os.path.join(d, rel)
    # Only consider candidates in this run's plan, never old maps or partially
    # downloaded inputs. Prototype chapters predate the per-book directories.
    proto_rel = os.path.join("hesperian", os.path.basename(rel)) if rel.startswith("hesperian/") else rel
    proto = os.path.join("prototype/downloads", proto_rel)
    if (not os.path.lexists(p) and not os.path.exists(p + ".aria2") and exp_size
            and os.path.isfile(proto) and not os.path.islink(proto) and not os.path.exists(proto + ".aria2")
            and os.path.getsize(proto) == int(exp_size)):
        os.makedirs(os.path.dirname(p), exist_ok=True)
        try:
            os.link(proto, p)
        except OSError:
            pass  # Different filesystem; let aria2 fetch a private copy.
    done = os.path.exists(p) and not os.path.exists(p + ".aria2") and (not exp_size or os.path.getsize(p) == int(exp_size))
    if done and exp_sha:
        got = sha256(p)
        if got != exp_sha:
            print(f"CHECKSUM MISMATCH {rel}: expected {exp_sha}, got {got} (removing for re-fetch)", file=sys.stderr)
            # Unlink only drops this directory entry; other hardlinks keep the old bytes untouched.
            os.unlink(p)
            done = False
        else:
            verified += 1
    elif done:
        unverifiable += 1
    if not done:
        # aria2 resumes/truncates this path (and its .aria2 control) in place: hand it a private inode first.
        if break_link(p):
            broke += 1
        if break_link(p + ".aria2"):
            broke += 1
        keep.append(b)
tmp = inp + ".todo.tmp"
with open(tmp, "w", encoding="utf-8") as out:
    out.write("".join("".join(b) for b in keep))
os.replace(tmp, inp + ".todo")
if broke:
    print(f"broke {broke} shared hardlink(s) copy-on-write before re-fetch", file=sys.stderr)
print(f"{len(blocks)-len(keep)} already present ({verified} hash-verified, {unverifiable} size-only/no upstream hash), {len(keep)} to fetch")
EOF

scripts/fetch_mapviewer.sh "$D" || exit 1   # no-op when the pinned set is complete; repairs a damaged one
python3 -I scripts/fetch_release_map.py "$D" || exit 1

if [ ! -s release/aria2-input.txt.todo ]; then
  echo "nothing left to fetch"
  exit 0
fi
command -v aria2c >/dev/null 2>&1 || { echo "aria2c not found" >&2; exit 1; }
CA="${CA_BUNDLE:-/etc/ssl/cert.pem}"
[ -f "$CA" ] || { echo "CA bundle not found: $CA" >&2; exit 1; }

# Shared inodes in the todo list were broken copy-on-write by the filter above, so aria2
# resuming/overwriting its private copy cannot mutate prototype or pack files.
rc=0
aria2c -i release/aria2-input.txt.todo -d "$D" --ca-certificate="$CA" -j 4 -x 4 -s 4 -c \
  --auto-file-renaming=false --allow-overwrite=true --retry-wait=10 --max-tries=20 \
  --auto-save-interval=10 --summary-interval=120 --console-log-level=warn \
  --file-allocation=none || rc=$?
if [ "$rc" -ne 0 ]; then
  echo "aria2 failed (exit $rc)" >&2
  exit "$rc"
fi
