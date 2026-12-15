#!/bin/sh
# Estudely Ark: start the library on this computer (macOS and Linux).
#
#   ./Start-Library.sh           only this computer can use the library
#   ./Start-Library.sh --share   other phones/computers on the same Wi-Fi or hotspot can use it too
#
# Starts two small programs from Shared-Readers/ and opens START-HERE in your web browser:
#   kiwix-serve  reads the .zim archives (Wikipedia, guides, docs)   port 8470
#   miniserve    serves everything else (PDFs, maps, this page)      port 8471
# Close this window or press Ctrl+C to stop both. Nothing here uses the internet.

cd "$(dirname "$0")" || exit 1
ROOT="$(pwd)"

case "$(uname -s)-$(uname -m)" in
  Darwin-arm64)                P=macos-arm64 ;;
  Darwin-x86_64)               P=macos-x64 ;;
  Linux-x86_64)                P=linux-x64 ;;
  Linux-aarch64|Linux-arm64)   P=linux-arm64 ;;
  *) echo "Sorry, this system is not supported: $(uname -sm)"; exit 1 ;;
esac

LIB_PORT=${LIB_PORT:-8470}
FILE_PORT=${FILE_PORT:-8471}
AI_PORT=${AI_PORT:-8472}
for port in "$LIB_PORT" "$FILE_PORT" "$AI_PORT"; do
  case "$port" in *[!0-9]*|??????*) echo "Invalid port: $port" >&2; exit 1 ;; esac
  if [ "$port" -lt 1 ] || [ "$port" -gt 65535 ]; then echo "Invalid port: $port" >&2; exit 1; fi
done
SHARE=${1:-}
if [ "$SHARE" = "--share" ]; then
  KIWIX_ADDR=ipv4
  FILE_ADDR=0.0.0.0
else
  KIWIX_ADDR=127.0.0.1
  FILE_ADDR=127.0.0.1
fi

lan_ipv4_addresses() {
  if ADDRS=$(ip -4 -o addr show up 2>/dev/null); then
    printf '%s\n' "$ADDRS" | awk '$3 == "inet" { print $4 }'
  elif ADDRS=$(hostname -I 2>/dev/null); then
    printf '%s\n' "$ADDRS"
  else
    ifconfig 2>/dev/null | awk '$1 == "inet" { print $2 }'
  fi | awk '{
    for (i = 1; i <= NF; i++) {
      sub(/^addr:/, "", $i)
      sub(/\/.*/, "", $i)
      if ($i ~ /^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$/ && $i !~ /^127\./ && !seen[$i]++)
        print $i
    }
  }'
}

KIWIX="$ROOT/Shared-Readers/kiwix-serve/$P/kiwix-serve"
MINI="$ROOT/Shared-Readers/miniserve/$P/miniserve"
for b in "$KIWIX" "$MINI"; do
  [ -f "$b" ] || { echo "Missing $b"; echo "Download the Shared-Readers folder too."; exit 1; }
done
# Collect every .zim archive in the modules that were downloaded (paths may contain spaces).
# Manifest paths cannot contain newlines. Preserve spaces and literal glob characters.
saved_ifs=$IFS
IFS='
'
set -f
# shellcheck disable=SC2046 # Newline-only splitting with glob expansion disabled above.
set -- $(for dir in Core Extras; do
  if [ -d "$dir" ]; then find "$dir" -type f -name '*.zim'; fi
done)
set +f
IFS=$saved_ifs
if [ $# -eq 0 ]; then echo "No .zim archives found under Core/ or Extras/. Only PDFs and maps will be available."; fi

PIDS=""
cleanup() { for pid in $PIDS; do kill "$pid" 2>/dev/null; done; }
trap cleanup EXIT
trap 'exit 0' INT TERM

prepare() {
  case "$P" in macos-*) xattr -d com.apple.quarantine "$1" 2>/dev/null ;; esac
  chmod +x "$1" 2>/dev/null
}
if [ $# -gt 0 ]; then
  prepare "$KIWIX"
  "$KIWIX" --address="$KIWIX_ADDR" --port="$LIB_PORT" --nodatealiases --blockexternal --attachToProcess=$$ "$@" &
  PIDS="$PIDS $!"
fi
prepare "$MINI"
"$MINI" --interfaces "$FILE_ADDR" --port "$FILE_PORT" --index START-HERE.html --title "Estudely Ark" --quiet "$ROOT" &
PIDS="$PIDS $!"

ready() {
  if command -v curl >/dev/null 2>&1; then
    curl -q --noproxy '*' -fs --max-time 1 -o /dev/null "$1"
  elif command -v wget >/dev/null 2>&1; then
    wget --no-proxy -q -t 1 -T 1 -O /dev/null "$1"
  else
    # Minimal Linux installations may have neither client. The page also checks the readers.
    return 0
  fi
}
PAGE="http://127.0.0.1:$FILE_PORT/START-HERE.html"
attempt=0
while :; do
  for pid in $PIDS; do
    if ! kill -0 "$pid" 2>/dev/null; then
      echo "Library startup failed. Check ports $LIB_PORT and $FILE_PORT and the program permissions." >&2
      exit 1
    fi
  done
  if ready "$PAGE" && { [ "$#" -eq 0 ] || ready "http://127.0.0.1:$LIB_PORT/"; }; then break; fi
  attempt=$((attempt + 1))
  if [ "$attempt" -ge 60 ]; then echo "The library did not respond. Check ports $FILE_PORT and $LIB_PORT." >&2; exit 1; fi
  sleep 0.25
done
URL="$PAGE?lib=$LIB_PORT&ai=$AI_PORT"
if [ "$SHARE" = "--share" ]; then
  ADDRESSES=$(lan_ipv4_addresses)
  URL="$URL&share=$(printf '%s\n' "$ADDRESSES" | paste -sd ',' -)"
fi
echo
echo "  Library is running. Open this in your web browser:  $URL"
if [ "$SHARE" = "--share" ]; then
  printf '%s\n' "$ADDRESSES" | while IFS= read -r IP; do
    [ -n "$IP" ] || continue
    echo "  Other devices on the same Wi-Fi can open:          http://$IP:$FILE_PORT/START-HERE.html?lib=$LIB_PORT"
  done
fi
echo "  Press Ctrl+C or close this window to stop."
echo
if [ -z "${NO_BROWSER:-}" ]; then
  case "$P" in
    macos-*) open "$URL" ;;
    linux-*) command -v xdg-open >/dev/null 2>&1 && xdg-open "$URL" >/dev/null 2>&1 ;;
  esac
fi
wait
