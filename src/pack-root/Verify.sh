#!/bin/sh
# Estudely Ark: check that this copy is genuine and undamaged (macOS and Linux).
#
#   ./Verify.sh
#
# 1. Checks MANIFEST.tsv was signed by the Estudely Ark project key (needs ssh-keygen, part of OpenSSH).
# 2. Checks every file you have against the size and SHA-256 fingerprint in MANIFEST.tsv.
#    Modules you chose not to download are listed as "not downloaded", which is fine.
#
# IMPORTANT: compare the key fingerprint printed below with the one published OUTSIDE this pack
# (project page, the message you got the pack from, or the printed card). A forged pack can include a forged key.

cd "$(dirname "$0")" || exit 1
NS=estudely-ark
SIGNER=estudely-ark-release
signature=unchecked
say() {
  printf '%s\n' "$1"
  if [ "$hindi" = yes ]; then printf '%s\n' "$2"; fi
}
hindi=no
if [ "${1:-}" = --hi ]; then hindi=yes; fi

if [ ! -f MANIFEST.tsv ] || [ ! -f MANIFEST.tsv.sig ] || [ ! -f KEYS/allowed_signers ]; then
  say "MANIFEST.tsv, MANIFEST.tsv.sig or KEYS/allowed_signers is missing. Download the top-level files too." \
      "जाँच की फ़ाइलें नहीं मिलीं। मुख्य फ़ोल्डर की फ़ाइलें और KEYS भी डाउनलोड करें।"
  exit 2
fi

# Display exactly the one key the project ships. The fingerprint is SHA-256
# of the decoded SSH public key, encoded as base64 without padding.
key=$(awk 'NR == 1 && NF == 4 && $3 == "ssh-ed25519" { key=$4 } END { if (NR == 1) print key }' KEYS/allowed_signers)
fingerprint=
if [ -n "$key" ] && command -v ssh-keygen >/dev/null 2>&1; then
  fingerprint=$(printf 'ssh-ed25519 %s\n' "$key" | ssh-keygen -E sha256 -lf - 2>/dev/null | awk '{print $2}')
elif [ -n "$key" ] && command -v openssl >/dev/null 2>&1; then
  fingerprint=$(printf '%s' "$key" | openssl base64 -d -A | openssl dgst -sha256 -binary |
    openssl base64 -A | awk 'length == 44 { sub(/=$/, ""); print "SHA256:" $0 }')
fi
say "Signing key (compare with a trusted fingerprint outside this pack): ${fingerprint:-unavailable}" \
    "इस कुंजी का फ़िंगरप्रिंट पैक के बाहर किसी भरोसेमंद स्रोत से मिलाएँ।"
if [ -n "$fingerprint" ] && command -v ssh-keygen >/dev/null 2>&1; then
  # A launch failure or an older OpenSSH version can also return a nonzero status.
  if details=$(LC_ALL=C ssh-keygen -Y verify -f KEYS/allowed_signers -I "$SIGNER" -n "$NS" -s MANIFEST.tsv.sig 2>&1 < MANIFEST.tsv); then
    signature=good
    say "Signature: GOOD (matches the supplied key)." "हस्ताक्षर दी गई कुंजी से मेल खाते हैं।"
  else
    case "$details" in
      *"Could not verify signature."*)
        signature=bad
        say "Signature: BAD. Do not trust this copy." "हस्ताक्षर गलत हैं। इस प्रति पर भरोसा न करें।"
        ;;
    esac
  fi
fi
if [ "$signature" = unchecked ]; then
  say "Signature: could not check. Check the key file and OpenSSH installation. File checks below still run." \
      "हस्ताक्षर की जाँच नहीं हो सकी। कुंजी और OpenSSH जाँचें। फ़ाइलों की जाँच जारी है।"
fi
echo

TAB="$(printf '\t')"
tmp=$(mktemp -d) || exit 1
set --
trap 'if [ "$#" -gt 0 ]; then kill "$@" 2>/dev/null; fi; rm -rf "$tmp"' EXIT
trap 'exit 1' HUP INT TERM
# Feed a bounded number of workers, including on macOS's stock /bin/sh.
# Keep filenames as data (including spaces, apostrophes and glob characters).
total=$(awk -F "$TAB" -v dir="$tmp" '
  /^#/ || !length { next }
  NF != 3 || $1 ~ /(^\/|(^|\/)\.\.(\/|$))/ || !length($1) || $2 !~ /^[0-9]+$/ ||
    length($3) != 64 || $3 ~ /[^0-9a-f]/ { exit 1 }
  { print > (dir "/" (n++ % 4)) }
  END { print n+0 }
' MANIFEST.tsv) || { say "Invalid MANIFEST.tsv." "MANIFEST.tsv का प्रारूप गलत है।"; exit 1; }
say "Checking $total listed files..." "सूची की $total फ़ाइलों की जाँच हो रही है…"
hash_file() {
  if command -v sha256sum >/dev/null 2>&1; then sha256sum; else shasum -a 256; fi
}
check_part() {
  checked=0; damaged=0; missing=0; skipped=0
  while IFS="$TAB" read -r path bytes sum; do
    if [ ! -f "$path" ]; then
      if [ "${path%/*}" != "$path" ] && [ ! -d "${path%/*}" ]; then
        skipped=$((skipped+1))
      else
        missing=$((missing+1))
        printf 'MISSING (check your selection): %s\n' "$path"
      fi
      continue
    fi
    size=$(wc -c < "$path")
    if [ "$bytes" -ge 50000000 ] || [ $(((checked+damaged) % 50)) -eq 0 ]; then
      printf 'Checking: %s (%s bytes)\n' "$path" "$bytes"
    fi
    if [ "$size" -eq "$bytes" ] 2>/dev/null && got=$(hash_file < "$path") && [ "${got%% *}" = "$sum" ]; then
      checked=$((checked+1))
    else
      damaged=$((damaged+1))
      printf 'DAMAGED OR CHANGED: %s\n' "$path"
    fi
  done < "$tmp/$1"
  printf '%s %s %s %s\n' "$checked" "$damaged" "$missing" "$skipped" > "$tmp/$1.count"
}
for part in 0 1 2 3; do
  [ -f "$tmp/$part" ] || continue
  check_part "$part" &
  set -- "$@" "$!"
done
while [ "$#" -gt 0 ]; do
  wait "$1" || exit 1
  shift
done
ok=0; bad=0; absent=0; omitted=0
for result in "$tmp"/*.count; do
  [ -f "$result" ] || continue
  read -r checked damaged missing skipped < "$result" || exit 1
  ok=$((ok+checked)); bad=$((bad+damaged)); absent=$((absent+missing)); omitted=$((omitted+skipped))
done
if [ $((ok+bad+absent+omitted)) -ne "$total" ]; then echo "File check incomplete."; exit 1; fi

# Extra files are outside the signature, including ordinary OS metadata.
extras=$(find . \( -type f -o -type l \) -print | awk -F "$TAB" '
  FILENAME == "MANIFEST.tsv" { listed[$1] = 1; next }
  {
    sub(/^\.\//, "")
    if ($0 != "MANIFEST.tsv" && $0 != "MANIFEST.tsv.sig" && $0 != "KEYS/allowed_signers" && !($0 in listed))
      print "UNLISTED: " $0
  }
' MANIFEST.tsv -) || exit 1
if [ -n "$extras" ]; then printf '%s\n' "$extras"; fi

say "Files OK: $ok   Damaged/changed: $bad   Missing in present folders: $absent   Not downloaded: $omitted" \
    "सही: $ok   खराब या बदली हुई: $bad   फ़ोल्डर में नहीं मिलीं: $absent   डाउनलोड नहीं की गईं: $omitted"
if [ "$bad" -gt 0 ] || [ "$signature" = bad ]; then
  say "RESULT: PROBLEM FOUND. Re-download the files listed above, or get the pack from another source." \
      "समस्या मिली। ऊपर बताई गई फ़ाइलें फिर से डाउनलोड करें या भरोसेमंद स्रोत से नई प्रति लें।"
  exit 1
fi
if [ "$ok" -eq 0 ]; then
  say "RESULT: No listed files were verified. Download the pack contents and try again." \
      "सूची की कोई फ़ाइल नहीं मिली। पैक डाउनलोड करके फिर से जाँचें।"
  exit 1
fi
if [ "$signature" = unchecked ]; then
  say "RESULT: The files you have match the manifest, but the signature could not be checked. Authenticity is NOT confirmed." \
      "फ़ाइलें सूची से मेल खाती हैं। हस्ताक्षर जाँचे बिना इनके स्रोत की पुष्टि नहीं हो सकती।"
  exit 3
fi
say "RESULT: The listed files present are undamaged." "सूची में शामिल जो फ़ाइलें मिलीं, वे सही हैं।"
say "Authenticity: trust them only if the signing fingerprint matches a trusted source." \
    "फ़िंगरप्रिंट भरोसेमंद स्रोत से मिलने पर ही इन फ़ाइलों पर भरोसा करें।"
if [ -n "$extras" ]; then say "Unlisted files are unverified." "सूची से बाहर की फ़ाइलें नहीं जाँची गई हैं।"; fi
exit 0
