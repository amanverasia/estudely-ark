#!/bin/sh
# Resumable fetch of "<relpath>\t<url>" lines into a destination dir.
set -u
usage() { echo "usage: scripts/fetch.sh URLS.tsv DESTDIR"; }
case "${1:-}" in
  -h|--help) usage; exit 0 ;;
esac
[ "$#" -eq 2 ] || { usage >&2; exit 1; }
dest=$2
tab=$(printf '\t')
cr=$(printf '\r')
status=0
while IFS="$tab" read -r rel url || [ -n "$rel$url" ]; do
  rel=${rel%"$cr"}
  url=${url%"$cr"}
  case "$rel" in ''|'#'*) continue ;; esac
  echo "$(date '+%H:%M:%S') START $rel"
  if [ -n "$url" ] && mkdir -p "$dest/$(dirname "$rel")" &&
     curl -fL --retry 5 --retry-delay 5 -C - -sS -o "$dest/$rel" -- "$url" &&
     size=$(wc -c < "$dest/$rel"); then
    echo "$(date '+%H:%M:%S') OK $rel ${size##* }"
  else
    echo "$(date '+%H:%M:%S') FAIL $rel" >&2
    status=1
  fi
done < "$1" || exit 1
echo DONE
exit "$status"
