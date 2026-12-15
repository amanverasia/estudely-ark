#!/bin/sh
# CI test of a (partial) built pack on Linux x64: launchers via `sh`, library server, map assets, Verify, AI.
#   scripts/ci/linux_test.sh PACK [--no-ai]
set -u
PACK=$(cd "$1" && pwd); NOAI=${2:-}
fail=0
check() { name=$1; shift; if "$@" >/tmp/check.out 2>&1; then echo "PASS  $name"; r=PASS; else echo "FAIL  $name"; sed 's/^/  /' /tmp/check.out | tail -15; fail=1; r=FAIL; fi
  [ -n "${GITHUB_STEP_SUMMARY:-}" ] && echo "| $r | $name |" >> "$GITHUB_STEP_SUMMARY"; }
code() { curl -s -o /dev/null -w '%{http_code}' "$@"; }
wait_url() { i=0; while [ $i -lt "$2" ]; do [ "$(code "$1")" = 200 ] && return 0; sleep 2; i=$((i+2)); done; return 1; }
[ -n "${GITHUB_STEP_SUMMARY:-}" ] && printf '| Result | Test |\n|---|---|\n' >> "$GITHUB_STEP_SUMMARY"

# Torrent clients and FAT/exFAT drives can drop the executable bit: test the `sh` route on non-executable files.
chmod -x "$PACK"/*.sh "$PACK"/*.command
verify_signed() {
  output=$(sh "$PACK/Verify.sh") || { echo "$output"; return 1; }
  printf '%s\n' "$output" | grep -F 'Signature: GOOD' &&
    printf '%s\n' "$output" | grep -Fx 'RESULT: The listed files present are undamaged.'
}
verify_without_ssh_keygen() (
  tools_dir=$(mktemp -d) || exit 1
  trap 'rm -rf "$tools_dir"' EXIT
  for tool in dirname sha256sum wc find awk mktemp rm openssl; do
    ln -s "$(command -v "$tool")" "$tools_dir/$tool" || exit 1
  done
  status=0
  output=$(PATH="$tools_dir" /bin/sh "$PACK/Verify.sh") || status=$?
  printf '%s\n' "$output"
  expected=$(awk '{print $3" "$4}' "$PACK/KEYS/allowed_signers" | ssh-keygen -lf - | awk '{print $2}')
  [ "$status" -eq 3 ] &&
    [ -n "$expected" ] && printf '%s\n' "$output" | grep -F "$expected" &&
    printf '%s\n' "$output" | grep -Fx 'RESULT: The files you have match the manifest, but the signature could not be checked. Authenticity is NOT confirmed.' &&
    ! printf '%s\n' "$output" | grep -q 'genuine and undamaged'
)
check 'Verify.sh via sh reports file integrity and matching signature' verify_signed
check 'Verify.sh without ssh-keygen reports unconfirmed authenticity' verify_without_ssh_keygen

NO_BROWSER=1 sh "$PACK/Start-Library.sh" > /tmp/lib.log 2>&1 &
LIB=$!
check 'Start-Library.sh serves START-HERE' wait_url http://127.0.0.1:8471/START-HERE.html 60
check 'kiwix-serve runs' wait_url http://127.0.0.1:8470/ 30
check 'ZIM opens by undated alias' test "$(code -L http://127.0.0.1:8470/content/zimgit-water_en/)" = 200
check 'Full-text search inside a ZIM' sh -c "curl -s 'http://127.0.0.1:8470/search?books.name=devdocs_en_python_2026-10&pattern=list' | grep -q results"
check 'Map fonts via HTTP Range (206)' test "$(code -r 0-99 http://127.0.0.1:8471/Core/05-Maps/Desktop-Map/fonts/glyphs.bin)" = 206
check 'Map place search index served' test "$(code http://127.0.0.1:8471/Core/05-Maps/Desktop-Map/places.tsv)" = 200
kill $LIB; sleep 2

if [ "$NOAI" != "--no-ai" ] && [ -f "$PACK/AI/Gemma-4-E4B/gemma-4-E4B_q4_0-it.gguf" ]; then
  AI_ARGS="-t 4" sh "$PACK/Start-AI.sh" > /tmp/ai.log 2>&1 &
  AI=$!
  check 'Start-AI.sh: llama-server becomes healthy' wait_url http://127.0.0.1:8472/health 600
  check 'AI answers a question (text)' sh -c "curl -s -m 900 http://127.0.0.1:8472/v1/chat/completions -H 'Content-Type: application/json' \
    -d '{\"messages\":[{\"role\":\"user\",\"content\":\"What is the capital of India? Answer in one short sentence.\"}],\"max_tokens\":40}' | tee /dev/stderr | grep -q Delhi"
  kill $AI 2>/dev/null; tail -5 /tmp/ai.log
fi
exit $fail
