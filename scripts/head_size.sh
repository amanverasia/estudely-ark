#!/bin/sh
# Print "<url>\t<bytes>" using a HEAD request (follows redirects).
set -eu
usage() { echo "usage: scripts/head_size.sh URL"; }
case "${1:-}" in -h|--help) usage; exit 0 ;; esac
[ "$#" -eq 1 ] && [ -n "$1" ] || { usage >&2; exit 1; }
headers=$(curl -fsSIL --max-time 30 -- "$1")
# Each redirect starts a new block; an intermediate length is not the file size.
size=$(printf '%s\n' "$headers" | tr -d '\r' | awk '
  /^HTTP\// { status=$2; n=""; next }
  tolower($1) == "content-length:" { n=(NF == 2 ? $2 : "") }
  END { if (status ~ /^2[0-9][0-9]$/ && n ~ /^[0-9]+$/) print n }
')
[ -n "$size" ] || { echo "head_size.sh: no valid final Content-Length for $1" >&2; exit 1; }
printf '%s\t%s\n' "$1" "$size"
