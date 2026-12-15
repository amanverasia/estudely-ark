#!/bin/sh
# Estimate size from Apache ETag "<size-hex>-<mtime-hex>" when no Content-Length is sent.
# Print "<url>\t<bytes>". Fail loudly, with nothing on stdout, if the final
# response has no usable ETag instead of reporting a plausible-looking 0.
set -u
case "${1:-}" in -h|--help) echo "usage: etag_size.sh URL"; exit 0 ;; esac
[ $# -eq 1 ] && [ -n "$1" ] || { echo "usage: etag_size.sh URL" >&2; exit 1; }
url=$1

headers=$(curl -sIL --max-time 30 -- "$url") || { echo "etag_size.sh: HEAD request failed for $url" >&2; exit 1; }
headers=$(printf '%s\n' "$headers" | tr -d '\r')

# curl -IL prints one header block per response. Only the final block (after
# any redirects) describes the target, so take the ETag from there and treat
# a non-2xx final status (e.g. an error page carrying an ETag) as a failure.
status=$(printf '%s\n' "$headers" | awk '/^HTTP\// {code = $2} END {print code}')
if [ -n "$status" ]; then
  case "$status" in
    2[0-9][0-9]) ;;
    *) echo "etag_size.sh: HTTP $status for $url" >&2; exit 1 ;;
  esac
  final=$(printf '%s\n' "$headers" | awk '/^HTTP\// {buf = ""; next} {buf = buf $0 "\n"} END {printf "%s", buf}')
else
  final=$headers
fi

etag_line=$(printf '%s\n' "$final" | grep -i '^etag:' | tail -1)
[ -n "$etag_line" ] || { echo "etag_size.sh: no ETag header in response for $url" >&2; exit 1; }

# ETag value, minus the header name, quotes, CR and any weak-validator prefix.
value=$(printf '%s' "$etag_line" | sed -E 's/^[^:]*:[[:space:]]*//' | tr -d '\r"' | sed 's/[[:space:]][[:space:]]*$//')
case "$value" in
  W/*|w/*) value=${value#*/} ;;
esac
case "$value" in
  -*)
    echo "etag_size.sh: ETag with empty size in response for $url: $etag_line" >&2
    exit 1
    ;;
  *-*) e=${value%%-*} ;;
  *)
    echo "etag_size.sh: ETag is not \"<size-hex>-<mtime-hex>\" in response for $url: $etag_line" >&2
    exit 1
    ;;
esac
[ -n "$e" ] || { echo "etag_size.sh: ETag with empty size in response for $url: $etag_line" >&2; exit 1; }
case "$e" in
  *[!0-9a-fA-F]*)
    echo "etag_size.sh: invalid hex size '$e' in ETag in response for $url: $etag_line" >&2
    exit 1
    ;;
esac

# Portable hex-to-decimal conversion (no bash/zsh $((16#...))).
size=0
rest=$e
while [ -n "$rest" ]; do
  c=$(printf '%.1s' "$rest")
  rest=${rest#?}
  case "$c" in
    0) v=0 ;; 1) v=1 ;; 2) v=2 ;; 3) v=3 ;; 4) v=4 ;;
    5) v=5 ;; 6) v=6 ;; 7) v=7 ;; 8) v=8 ;; 9) v=9 ;;
    a|A) v=10 ;; b|B) v=11 ;; c|C) v=12 ;;
    d|D) v=13 ;; e|E) v=14 ;; f|F) v=15 ;;
    *) echo "etag_size.sh: invalid hex size '$e' in ETag in response for $url: $etag_line" >&2; exit 1 ;;
  esac
  size=$((size * 16 + v))
done
printf '%s\t%s\n' "$url" "$size"
