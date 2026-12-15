#!/bin/sh
# Maintainer only: sign a built pack's MANIFEST.tsv with the project's Ed25519 SSH key.
#
#   scripts/sign_manifest.sh [--dry-run | --force] PRIVATE_KEY PACK_DIR
#
# Writes PACK_DIR/MANIFEST.tsv.sig and PACK_DIR/KEYS/allowed_signers (public key only).
# The private key must never be inside PACK_DIR or this repository.
set -eu
usage() { echo "usage: scripts/sign_manifest.sh [--dry-run | --force] PRIVATE_KEY PACK_DIR"; }
case "${1:-}" in
  -h|--help) usage; exit 0 ;;
esac
FORCE=0
DRY=0
if [ "${1:-}" = "--dry-run" ]; then
  DRY=1
  shift
fi
if [ "${1:-}" = "--force" ]; then
  FORCE=1
  shift
fi
[ $# -eq 2 ] || { usage >&2; exit 1; }
KEY=$1; PACK=$2
[ -f "$KEY" ] || { echo "REFUSED: private key not found: $KEY" >&2; exit 1; }
[ -f "$KEY.pub" ] || { echo "REFUSED: public key not found: $KEY.pub" >&2; exit 1; }
[ -d "$PACK" ] || { echo "REFUSED: pack directory not found: $PACK" >&2; exit 1; }
[ -f "$PACK/MANIFEST.tsv" ] || { echo "REFUSED: missing $PACK/MANIFEST.tsv" >&2; exit 1; }
if [ -f "$PACK/MANIFEST.tsv.sig" ] && [ "$FORCE" != "1" ]; then
  echo "REFUSED: $PACK/MANIFEST.tsv.sig already exists (pass --force to re-sign)" >&2
  exit 1
fi
case "$(cd "$(dirname "$KEY")" && pwd)/" in "$(cd "$PACK" && pwd)/"*) echo "refusing: private key is inside the pack" >&2; exit 1;; esac

# Validate the public key before anything is written: a failing `cut` inside a
# printf argument is masked (printf still succeeds) and would silently write an
# empty key into allowed_signers. Derive the candidate line here, require
# exactly "ssh-ed25519 <base64>" on one line, and let ssh-keygen parse the key.
PUB_RAW=$(cat "$KEY.pub") || { echo "REFUSED: cannot read public key: $KEY.pub" >&2; exit 1; }
[ -n "$PUB_RAW" ] || { echo "REFUSED: public key is empty: $KEY.pub" >&2; exit 1; }
NL='
'
case "$PUB_RAW" in
  *"$NL"*) echo "REFUSED: public key must contain exactly one line: $KEY.pub" >&2; exit 1 ;;
esac
PUB_LINE=$(cut -d' ' -f1,2 "$KEY.pub") || { echo "REFUSED: cannot read public key: $KEY.pub" >&2; exit 1; }
[ -n "$PUB_LINE" ] || { echo "REFUSED: public key is empty or malformed: $KEY.pub" >&2; exit 1; }
case "$PUB_LINE" in
  *"$NL"*) echo "REFUSED: public key must contain exactly one line: $KEY.pub" >&2; exit 1 ;;
esac
KEYTYPE=$(printf '%s\n' "$PUB_LINE" | awk '{print $1}')
KEYBLOB=$(printf '%s\n' "$PUB_LINE" | awk '{print $2}')
NFIELDS=$(printf '%s\n' "$PUB_LINE" | awk '{print NF}')
[ "$NFIELDS" = "2" ] || { echo "REFUSED: malformed public key (expected '<type> <key>'): $KEY.pub" >&2; exit 1; }
[ "$KEYTYPE" = "ssh-ed25519" ] || { echo "REFUSED: public key is not ssh-ed25519 ($KEYTYPE): $KEY.pub" >&2; exit 1; }
printf '%s' "$KEYBLOB" | grep -Eq '^[A-Za-z0-9+/]+={0,2}$' || { echo "REFUSED: malformed public key material in $KEY.pub" >&2; exit 1; }
FP_LINE=$(ssh-keygen -lf "$KEY.pub") || { echo "REFUSED: malformed public key (ssh-keygen cannot parse it): $KEY.pub" >&2; exit 1; }

if command -v python3 >/dev/null 2>&1 && python3 -c "" >/dev/null 2>&1; then
  PY=python3
else
  PY=python
fi

"$PY" -I - "$PACK" <<'EOF'
import os, re, sys

pack = os.path.abspath(sys.argv[1])
manifest_path = os.path.join(pack, "MANIFEST.tsv")
sha256_re = re.compile(r"^[0-9a-f]{64}$")
allowed_unlisted = {"MANIFEST.tsv", "MANIFEST.tsv.sig", "KEYS/allowed_signers"}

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
        if not sha256_re.fullmatch(sha):
            errors.append(f"MANIFEST.tsv:{lineno}: invalid sha256 {sha!r}")
            continue
        low = rel.casefold()
        if rel in entries or low in seen_lower:
            errors.append(f"MANIFEST.tsv:{lineno}: duplicate or case-colliding path {rel!r}")
            continue
        seen_lower.add(low)
        entries[rel] = size

if not entries and not errors:
    errors.append("MANIFEST.tsv contains no file entries")

disk_files = {}
for root, dirs, names in os.walk(pack):
    kept_dirs = []
    for dname in sorted(dirs):
        if dname.startswith("."):
            continue
        full_d = os.path.join(root, dname)
        if os.path.islink(full_d):
            errors.append(f"symlink directory not allowed in pack: {os.path.relpath(full_d, pack)}")
            continue
        kept_dirs.append(dname)
    dirs[:] = kept_dirs
    for fname in sorted(names):
        if fname.startswith(".") or fname.endswith((".aria2", ".part")):
            continue
        full = os.path.join(root, fname)
        rel = os.path.relpath(full, pack).replace(os.sep, "/")
        if os.path.islink(full):
            errors.append(f"symlink not allowed in pack: {rel}")
            continue
        disk_files[rel] = os.path.getsize(full)

for rel in sorted(set(disk_files) - set(entries) - allowed_unlisted):
    errors.append(f"unlisted file on disk (not in MANIFEST.tsv): {rel}")

for rel, exp_size in entries.items():
    if rel not in disk_files:
        errors.append(f"missing file listed in MANIFEST.tsv: {rel}")
    elif disk_files[rel] != exp_size:
        errors.append(f"size mismatch {rel}: manifest {exp_size}, disk {disk_files[rel]}")

if errors:
    shown = errors[:20]
    msg = "REFUSED: MANIFEST.tsv validation failed:\n  " + "\n  ".join(shown)
    if len(errors) > len(shown):
        msg += f"\n  ... and {len(errors) - len(shown)} more error(s)"
    sys.exit(msg)
EOF

if [ "$DRY" = 1 ]; then
  printf 'Dry run: manifest, file sizes and public key checked. Would sign with %s\n' "$FP_LINE"
  exit 0
fi

# Stage both outputs beside their destinations and verify the signature
# against the staged allowed_signers before either is moved into place, so a
# failed write, sign or verify leaves any existing pair untouched.
TMP_SIGNERS=""
SIG_TMPDIR=""
cleanup() {
  if [ -n "$TMP_SIGNERS" ]; then rm -f "$TMP_SIGNERS"; fi
  if [ -n "$SIG_TMPDIR" ]; then rm -rf "$SIG_TMPDIR"; fi
}
trap cleanup EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM
mkdir -p "$PACK/KEYS"
TMP_SIGNERS=$(mktemp "$PACK/KEYS/.allowed_signers.XXXXXX") || { echo "REFUSED: cannot create a temporary file in $PACK/KEYS" >&2; exit 1; }
SIG_TMPDIR=$(mktemp -d "$PACK/.manifest-sign.XXXXXX") || { echo "REFUSED: cannot create a temporary directory in $PACK" >&2; exit 1; }
printf 'estudely-ark-release namespaces="estudely-ark" %s\n' "$PUB_LINE" > "$TMP_SIGNERS" || { echo "REFUSED: failed to write $PACK/KEYS/allowed_signers" >&2; exit 1; }
chmod 644 "$TMP_SIGNERS" || { echo "REFUSED: failed to prepare $PACK/KEYS/allowed_signers" >&2; exit 1; }
cp "$PACK/MANIFEST.tsv" "$SIG_TMPDIR/MANIFEST.tsv" || { echo "REFUSED: failed to copy MANIFEST.tsv for signing" >&2; exit 1; }
ssh-keygen -Y sign -f "$KEY" -n estudely-ark "$SIG_TMPDIR/MANIFEST.tsv" || { echo "REFUSED: signing MANIFEST.tsv failed" >&2; exit 1; }
[ -f "$SIG_TMPDIR/MANIFEST.tsv.sig" ] || { echo "REFUSED: signing produced no MANIFEST.tsv.sig" >&2; exit 1; }
ssh-keygen -Y verify -f "$TMP_SIGNERS" -I estudely-ark-release -n estudely-ark -s "$SIG_TMPDIR/MANIFEST.tsv.sig" < "$PACK/MANIFEST.tsv" >/dev/null 2>&1 || { echo "REFUSED: signature does not verify against $KEY.pub (does the public key match the private key?)" >&2; exit 1; }
mv "$SIG_TMPDIR/MANIFEST.tsv.sig" "$PACK/MANIFEST.tsv.sig" || { echo "REFUSED: failed to write $PACK/MANIFEST.tsv.sig" >&2; exit 1; }
mv "$TMP_SIGNERS" "$PACK/KEYS/allowed_signers" || { echo "REFUSED: failed to write $PACK/KEYS/allowed_signers" >&2; exit 1; }
TMP_SIGNERS=""
echo "signed. Fingerprint to publish outside the pack:"
printf '%s\n' "$FP_LINE"
