#!/bin/sh
# Fetch the desktop map viewer's libraries, fonts and icons at pinned versions into DEST/mapviewer.
#   scripts/fetch_mapviewer.sh DEST
# Verify each library and the pinned basemaps-assets archive against SHA-256 before installing.
# The whole set is built and verified in a staging directory next to DEST and only then swapped into
# place, so an interrupted run cannot leave a half-installed set behind: the previous install stays
# untouched until its replacement is complete. A run that finds the complete pinned set already in
# place (VERSIONS.txt matching the pins, every library hash matching, fonts/sprites present) exits
# without downloading; anything missing or corrupted is fetched again, so damage left by an earlier
# interrupted run is repaired instead of being masked by a leftover VERSIONS.txt.
set -eu
usage() { echo "usage: scripts/fetch_mapviewer.sh [--dry-run] DEST"; }
dry=0
case "${1:-}" in
  -h|--help) usage; exit 0 ;;
  --dry-run) dry=1; shift ;;
esac
[ "$#" -eq 1 ] && [ -n "$1" ] || { usage >&2; exit 1; }
. "$(dirname "$0")/sha256_matches.sh"
DEST=$1/mapviewer
ASSETS_COMMIT=028c18f713baecad011301ff7a69acc39bcc2ae7
PARENT=$(dirname "$DEST")
STAGE=
OLD=
cleanup() {
  # Interrupted between moving the old install aside and the new one in: put the old one back.
  if [ -n "$OLD" ] && [ -e "$OLD" ] && [ ! -e "$DEST" ]; then
    mv "$OLD" "$DEST" 2>/dev/null || echo "Previous assets retained at $OLD" >&2
  fi
  [ -n "$STAGE" ] && rm -rf "$STAGE" || true
}
trap cleanup EXIT
trap 'exit 1' INT TERM HUP

# True when $1 holds the complete pinned set: VERSIONS.txt content matches the pins exactly, every
# library is present at its pinned SHA-256, and fonts/sprites are present.
is_complete() {
  printf 'maplibre-gl 5.24.1\npmtiles 4.5.0\n@protomaps/basemaps 5.7.2\nbasemaps-assets %s\n' "$ASSETS_COMMIT" | cmp -s - "$1/VERSIONS.txt" 2>/dev/null || return 1
  sha256_matches "$1/maplibre-gl.js" "a9c9e2aa36d4d5b63b131f27c1272f1a28883eeecc0eddd1e0dbfae4033bc7c9" || return 1
  sha256_matches "$1/maplibre-gl.css" "ab1e70d59ec40465bae7e7030da2f3ccf28133fd502e62bd598eefbadfd7a732" || return 1
  sha256_matches "$1/pmtiles.js" "caf981bc46f6327ee7e65d5dc964d89d38a69f60edca2bd4c5c890c21b554c6c" || return 1
  sha256_matches "$1/basemaps.js" "551864f01da1bfe3005e99987197f22f56d0c35f9a10fa1727a889e2434af16d" || return 1
  [ -d "$1/fonts" ] || return 1
  [ -n "$(find "$1/fonts" -type f -print 2>/dev/null | head -n 1)" ] || return 1
  for sprite in light.json light.png light@2x.json light@2x.png; do
    [ -s "$1/sprites/v4/$sprite" ] || return 1
  done
}

if [ -d "$DEST" ] && is_complete "$DEST"; then
  echo "map viewer assets already complete in $DEST"
  exit 0
fi

if [ "$dry" = 1 ]; then echo "Would fetch pinned map viewer assets into $DEST"; exit 0; fi
mkdir -p "$PARENT"
STAGE=$(mktemp -d "$PARENT/.mapviewer.stage.XXXXXX")
get() {  # url file sha256
  # Cache the original pinned files, not unpacked fonts or extracted symlinks.
  if [ -n "${CI_DOWNLOAD_CACHE:-}" ]; then
    cached=$CI_DOWNLOAD_CACHE/map-assets/$3
    if [ -f "$cached" ] && [ ! -L "$cached" ] && sha256_matches "$cached" "$3"; then
      cp "$cached" "$STAGE/$2"
      return
    fi
  fi
  curl -fsSL --retry 3 -o "$STAGE/$2.part" "$1" || { rm -f "$STAGE/$2.part"; exit 1; }
  sha256_matches "$STAGE/$2.part" "$3" || { echo "CHECKSUM MISMATCH $2" >&2; rm -f "$STAGE/$2.part"; exit 1; }
  mv "$STAGE/$2.part" "$STAGE/$2"
  if [ -n "${CI_DOWNLOAD_CACHE:-}" ]; then
    mkdir -p "$CI_DOWNLOAD_CACHE/map-assets"
    tmp=$(mktemp "$cached.XXXXXX")
    if ! cp "$STAGE/$2" "$tmp" || ! mv -f "$tmp" "$cached"; then
      rm -f "$tmp"
      exit 1
    fi
  fi
}
J=https://cdn.jsdelivr.net/npm
get $J/maplibre-gl@5.24.1/dist/maplibre-gl.js maplibre-gl.js a9c9e2aa36d4d5b63b131f27c1272f1a28883eeecc0eddd1e0dbfae4033bc7c9
get $J/maplibre-gl@5.24.1/dist/maplibre-gl.css maplibre-gl.css ab1e70d59ec40465bae7e7030da2f3ccf28133fd502e62bd598eefbadfd7a732
get $J/pmtiles@4.5.0/dist/pmtiles.js pmtiles.js caf981bc46f6327ee7e65d5dc964d89d38a69f60edca2bd4c5c890c21b554c6c
get $J/@protomaps/basemaps@5.7.2/dist/basemaps.js basemaps.js 551864f01da1bfe3005e99987197f22f56d0c35f9a10fa1727a889e2434af16d
TMP="$STAGE/.assets-tmp"
mkdir -p "$TMP"
get "https://codeload.github.com/protomaps/basemaps-assets/tar.gz/$ASSETS_COMMIT" .assets-tmp/assets.tar.gz 57e40e8c512bd8042d0a3a251f19d0d1c8523ad963c666c3c6643bada4dc92d0
tar xzf "$TMP/assets.tar.gz" -C "$TMP"
[ -d "$TMP/basemaps-assets-$ASSETS_COMMIT/fonts" ] || { echo "fonts missing in basemaps-assets tarball" >&2; exit 1; }
[ -d "$TMP/basemaps-assets-$ASSETS_COMMIT/sprites/v4" ] || { echo "sprites missing in basemaps-assets tarball" >&2; exit 1; }
mv "$TMP/basemaps-assets-$ASSETS_COMMIT/fonts" "$STAGE/fonts"
mkdir -p "$STAGE/sprites"
mv "$TMP/basemaps-assets-$ASSETS_COMMIT/sprites/v4" "$STAGE/sprites/v4"
rm -rf "$TMP"
printf 'maplibre-gl 5.24.1\npmtiles 4.5.0\n@protomaps/basemaps 5.7.2\nbasemaps-assets %s\n' "$ASSETS_COMMIT" > "$STAGE/VERSIONS.txt"
is_complete "$STAGE" || { echo "staged map viewer set is incomplete; refusing to install" >&2; exit 1; }

# Swap the verified staging directory in; until the mv below there is always a complete install (or
# none), never a set whose fonts/sprites were deleted in preparation for files that never arrived.
OLD="$STAGE.old"
if [ -e "$DEST" ] || [ -L "$DEST" ]; then
  mv "$DEST" "$OLD"
fi
mv "$STAGE" "$DEST" || exit 1
STAGE=
rm -rf "$OLD"
OLD=
echo "map viewer assets ready in $DEST"
