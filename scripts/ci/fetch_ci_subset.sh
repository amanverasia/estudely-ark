#!/bin/sh
# scripts/ci/fetch_ci_subset.sh DEST [--no-ai] [--dry-run]
set -eu
SCRIPT_DIR=$(dirname "$0")
PY=python3
if [ "${OS:-}" = Windows_NT ]; then PY=python; fi
"$PY" -I "$SCRIPT_DIR/fetch_subset.py" "$@"
for arg do
  case "$arg" in
    --dry-run|-h|--help) exit 0 ;;
    --no-ai|--) ;;
    *) dest=$arg ;;
  esac
done
"$SCRIPT_DIR/../fetch_mapviewer.sh" "$dest"
mkdir -p "$dest/geonames"
cp "$SCRIPT_DIR/geonames/IN.txt" "$SCRIPT_DIR/geonames/admin1CodesASCII.txt" "$dest/geonames/"
