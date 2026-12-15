#!/bin/sh
# Sign the Android release APKs and the Play bundle (AAB) on the maintainer's machine. The key never leaves it
# and the password is typed here, never stored. Unsigned files come from the build machine:
#   scripts/android_sync.sh assembleRelease bundleRelease
# If the build used ARK_BUILD_SUFFIX, set the same label for this command.
#
#   scripts/sign_apk.sh [--dry-run] [--force] [KEYSTORE] [ALIAS]     default ~/.estudely/ark-release.jks, alias "ark"
#
# Output: release/android/v<version>/EstudelyArk-<version>-<abi>.apk, EstudelyArk-<version>.aab,
# SHA256SUMS and SIGNING-TOOLS.txt
# Unsigned inputs are preserved in release/android/v<version>/unsigned/.
# Needs: java + jarsigner and the pinned apksigner.jar (see docs/publishing/CHECKLIST.md).
set -eu
FORCE="${ARK_FORCE:-0}"
DRY=0
usage() { echo "usage: scripts/sign_apk.sh [--dry-run] [--force] [KEYSTORE] [ALIAS]"; }
while [ "$#" -gt 0 ]; do
  case "$1" in
    -h|--help) usage; exit 0 ;;
    --dry-run) DRY=1 ;;
    --force) FORCE=1 ;;
    -*) usage >&2; exit 1 ;;
    *) break ;;
  esac
  shift
done
[ "$#" -le 2 ] || { usage >&2; exit 1; }
KS="${1:-$HOME/.estudely/ark-release.jks}"
ALIAS="${2:-ark}"
EXPECTED_CERT="${ARK_EXPECTED_CERT:-9cf9432f4270f8c3a54c677b349b319ea2981d93fb227e1f483fa47de680447d}"
cd "$(dirname "$0")/.."   # repo root, whatever folder this is run from
_h="${ARK_BUILD_HOST:-}"   # environment wins over local.env (e.g. a different build machine)
. scripts/local.env 2>/dev/null || { echo "missing scripts/local.env (see local.env.example)" >&2; exit 1; }
W="${_h:-$ARK_BUILD_HOST}"; K="$ARK_SSH_KEY"
. scripts/android_remote_args.sh
OUTPUTS="$(android_build_dir)/app/build/outputs"
SRC="$OUTPUTS/apk/release"
SIGNER="tools/android/apksigner.jar"
BUILD_TOOLS_VERSION="36.0.0"
EXPECTED_SIGNER_SHA256="3716d9311e55d2b0918a2fd9d54ba9e406c5f6abeea700b287f11259bc163dec"
[ -f "$KS" ] || { echo "keystore not found: $KS" >&2; exit 1; }
[ -f "$SIGNER" ] || { echo "missing $SIGNER (copy build-tools/$BUILD_TOOLS_VERSION/lib/apksigner.jar)" >&2; exit 1; }
SIGNER_SUM=$(shasum -a 256 "$SIGNER")
SIGNER_SHA256=${SIGNER_SUM%% *}
if [ "$SIGNER_SHA256" != "$EXPECTED_SIGNER_SHA256" ]; then
  echo "REFUSED: $SIGNER SHA-256 mismatch (got $SIGNER_SHA256, expected $EXPECTED_SIGNER_SHA256)" >&2
  echo "Copy lib/apksigner.jar from Android SDK Build Tools $BUILD_TOOLS_VERSION (see docs/publishing/CHECKLIST.md)." >&2
  exit 1
fi
# Use the jarsigner of the JDK that `java` belongs to: on macOS, /usr/bin/jarsigner is a stub that fails
# ("Unable to locate a Java Runtime") when no system JDK is registered, even if Homebrew's java is on PATH.
JAVA=$(command -v java)
JARSIGNER="$(dirname "$(realpath "$JAVA")")/jarsigner"
[ -x "$JARSIGNER" ] || JARSIGNER=jarsigner

SIGNED_LIST=""
JLOG=""
SUMS_TMP=""
TOOLS_TMP=""
TTY_STATE=""
restore_tty() {
  if [ -n "$TTY_STATE" ]; then
    stty "$TTY_STATE" 2>/dev/null || true
    TTY_STATE=""
  fi
}
cleanup() {
  restore_tty
  rm -f "$SIGNED_LIST" "$JLOG" "$SUMS_TMP" "$TOOLS_TMP"
}
trap cleanup EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM

META=$(ssh -n -o BatchMode=yes -i "$K" "$W" "cat '$SRC/output-metadata.json'") || {
  echo "failed to read $SRC/output-metadata.json from $W" >&2
  exit 1
}
VER=$(printf '%s\n' "$META" | grep -Eo '"versionName"[[:space:]]*:[[:space:]]*"[^"]*' | head -1 | sed 's/.*"//')
if [ -z "$VER" ] || ! printf '%s\n' "$VER" | grep -Eq '^[0-9]+(\.[0-9]+)+(-[0-9A-Za-z.-]+)?$'; then
  echo "REFUSED: invalid or empty versionName from $W:$SRC/output-metadata.json: '$VER'" >&2
  exit 1
fi
OUT="release/android/v$VER"
if [ "$FORCE" != "1" ] && { [ -f "$OUT/SHA256SUMS" ] || ls "$OUT"/EstudelyArk-* >/dev/null 2>&1; }; then
  echo "REFUSED: $OUT already contains signed outputs (pass --force or ARK_FORCE=1 to overwrite)" >&2
  exit 1
fi
AAB="$OUTPUTS/bundle/release/app-release.aab"
AAB_DIR=$(dirname "$AAB")
# Files already copied into $OUT/unsigned by other means (e.g. magic-wormhole, faster than scp) are used as they are,
# only if the exact non-hidden file set and every SHA-256 match the build machine's copy. Otherwise fetch cleanly with scp.
APK_SUMS=$(ssh -n -o BatchMode=yes -i "$K" "$W" "cd '$SRC' && sha256sum *-release-unsigned.apk") || {
  echo "REFUSED: failed to read unsigned APK checksums from $W:$SRC" >&2
  exit 1
}
[ -n "$APK_SUMS" ] || { echo "REFUSED: no unsigned release APKs found on $W" >&2; exit 1; }
AAB_SUM=$(ssh -n -o BatchMode=yes -i "$K" "$W" "cd ~/'$AAB_DIR' && [ -f app-release.aab ] && sha256sum app-release.aab || true") || {
  echo "REFUSED: failed to check AAB on $W" >&2
  exit 1
}
if [ -n "$AAB_SUM" ]; then
  HAVE_AAB=1
  REMOTE_SUMS=$(printf '%s\n%s\n' "$APK_SUMS" "$AAB_SUM")
else
  HAVE_AAB=0
  REMOTE_SUMS="$APK_SUMS"
fi

expected_list=$(printf '%s\n' "$REMOTE_SUMS" | awk '{print $2}' | LC_ALL=C sort)
if [ "$DRY" = 1 ]; then
  printf 'Dry run: would verify and sign these build outputs into %s:\n%s\n' "$OUT" "$expected_list"
  exit 0
fi
mkdir -p "$OUT/unsigned"
local_list=$(cd "$OUT/unsigned" && find . -maxdepth 1 -type f ! -name '.*' | sed 's|^\./||' | LC_ALL=C sort)
if [ -n "$local_list" ] && [ "$local_list" = "$expected_list" ] \
   && (cd "$OUT/unsigned" && printf '%s\n' "$REMOTE_SUMS" | shasum -a 256 -c - >/dev/null); then
  echo "using the unsigned files already in $OUT/unsigned (exact set and SHA-256 match the build machine)"
else
  [ -n "$local_list" ] && echo "files in $OUT/unsigned do not match the build machine; fetching clean copy with scp"
  (cd "$OUT/unsigned" && find . -maxdepth 1 -type f ! -name '.*' -delete)
  scp -i "$K" "$W:$SRC/*-release-unsigned.apk" "$OUT/unsigned/"
  if [ "$HAVE_AAB" = "1" ]; then
    scp -i "$K" "$W:$AAB" "$OUT/unsigned/"
  else
    echo "(no AAB on the build machine; run bundleRelease for Play)"
  fi
  (cd "$OUT/unsigned" && printf '%s\n' "$REMOTE_SUMS" | shasum -a 256 -c -) || {
    echo "REFUSED: downloaded unsigned files do not match remote SHA-256 sums" >&2
    exit 1
  }
fi

APKSIGNER_VERSION=$("$JAVA" --enable-native-access=ALL-UNNAMED -jar "$SIGNER" --version)
APK_JDK_VERSION=$("$JAVA" --version)
if [ "$HAVE_AAB" = "1" ]; then
  AAB_JDK_VERSION=$("$JARSIGNER" -J--version)
fi

printf "Keystore password for %s: " "$KS"
if TTY_STATE=$(stty -g 2>/dev/null); then
  stty -echo
fi
IFS= read -r ARK_KS_PASS
restore_tty
echo
export ARK_KS_PASS
SIGNED_LIST=$(mktemp)
# --alignment-preserved: keep the build's bytes exactly (AGP already aligns native libraries to 16 KB). Without it,
# apksigner 35+ re-aligns them and the signed APK no longer matches F-Droid's reproducible build of the same tag.
for u in "$OUT"/unsigned/*-release-unsigned.apk; do
  [ -f "$u" ] || { echo "REFUSED: no unsigned APKs in $OUT/unsigned" >&2; exit 1; }
  abi=$(basename "$u" | sed 's/^app-//; s/-release-unsigned.apk$//')
  out="$OUT/EstudelyArk-$VER-$abi.apk"
  "$JAVA" --enable-native-access=ALL-UNNAMED -jar "$SIGNER" sign --alignment-preserved --ks "$KS" --ks-key-alias "$ALIAS" --ks-pass env:ARK_KS_PASS --key-pass env:ARK_KS_PASS --out "$out" "$u"
  "$JAVA" --enable-native-access=ALL-UNNAMED -jar "$SIGNER" verify "$out"
  printf '%s\n' "EstudelyArk-$VER-$abi.apk" >> "$SIGNED_LIST"
  echo "signed $out"
done
if [ -f "$OUT/unsigned/app-release.aab" ]; then
  # App bundles use JAR signing; Play App Signing then re-signs the APKs it serves.
  "$JARSIGNER" -keystore "$KS" -storepass:env ARK_KS_PASS -keypass:env ARK_KS_PASS -sigalg SHA256withRSA -digestalg SHA-256 \
    -signedjar "$OUT/EstudelyArk-$VER.aab" "$OUT/unsigned/app-release.aab" "$ALIAS" >/dev/null
  JLOG=$(mktemp)
  if ! "$JARSIGNER" -verify "$OUT/EstudelyArk-$VER.aab" >"$JLOG" 2>&1; then
    cat "$JLOG" >&2
    echo "REFUSED: jarsigner -verify failed for $OUT/EstudelyArk-$VER.aab" >&2
    exit 1
  fi
  if ! grep -q "jar verified" "$JLOG"; then
    cat "$JLOG" >&2
    echo "REFUSED: unexpected jarsigner -verify output for $OUT/EstudelyArk-$VER.aab" >&2
    exit 1
  fi
  tail -1 "$JLOG"
  rm -f "$JLOG"; JLOG=""
  printf '%s\n' "EstudelyArk-$VER.aab" >> "$SIGNED_LIST"
  echo "signed $OUT/EstudelyArk-$VER.aab"
fi
unset ARK_KS_PASS
rm -f "$OUT"/*.idsig
CERT_OUT=$("$JAVA" --enable-native-access=ALL-UNNAMED -jar "$SIGNER" verify --print-certs "$OUT/EstudelyArk-$VER-universal.apk")
printf '%s\n' "$CERT_OUT" | grep -E "SHA-256 digest|DN:"
GOT_CERT=$(printf '%s\n' "$CERT_OUT" | awk '/SHA-256 digest:/ {print tolower($NF); exit}' | tr -d ':')
EXP_CERT=$(printf '%s' "$EXPECTED_CERT" | tr '[:upper:]' '[:lower:]' | tr -d ':')
if [ -z "$GOT_CERT" ] || [ "$GOT_CERT" != "$EXP_CERT" ]; then
  echo "REFUSED: signing certificate digest mismatch (got '$GOT_CERT', expected '$EXP_CERT')" >&2
  exit 1
fi
SUMS_TMP=$(mktemp "$OUT/.SHA256SUMS.XXXXXX")
TOOLS_TMP=$(mktemp "$OUT/.SIGNING-TOOLS.XXXXXX")
(
  cd "$OUT"
  while IFS= read -r fn; do
    [ -n "$fn" ] && shasum -a 256 "$fn" >> "${SUMS_TMP##*/}"
  done < "$SIGNED_LIST"
  {
    printf 'Android SDK Build Tools: %s\napksigner: %s\napksigner.jar SHA-256: %s\n' \
      "$BUILD_TOOLS_VERSION" "$APKSIGNER_VERSION" "$SIGNER_SHA256"
    printf '\nJDK used for APK signing:\n%s\n' "$APK_JDK_VERSION"
    if [ "$HAVE_AAB" = "1" ]; then
      printf '\nJDK used for AAB signing:\n%s\n' "$AAB_JDK_VERSION"
    fi
  } > "${TOOLS_TMP##*/}"
  mv "${TOOLS_TMP##*/}" SIGNING-TOOLS.txt
  mv "${SUMS_TMP##*/}" SHA256SUMS
  cat SHA256SUMS
)
