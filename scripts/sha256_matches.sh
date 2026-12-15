# Source this file to verify a file against a pinned SHA-256.
sha256_matches() (
  file=$1
  expected=$2
  if [ "${OS:-}" = Windows_NT ]; then
    native_path=$(cygpath -aw "$file") || exit 1
    MSYS2_ENV_CONV_EXCL=ARK_HASH_PATH ARK_HASH_PATH="$native_path" ARK_HASH_EXPECTED="$expected" \
      powershell.exe -NoProfile -NonInteractive -Command '
        $ErrorActionPreference = "Stop"
        $actual = (Get-FileHash -LiteralPath $env:ARK_HASH_PATH -Algorithm SHA256).Hash
        if ($actual -ne $env:ARK_HASH_EXPECTED) { exit 1 }
      '
  else
    cd "$(dirname "$file")" || exit 1
    if command -v sha256sum >/dev/null 2>&1; then
      printf '%s  %s\n' "$expected" "$(basename "$file")" | sha256sum -c - >/dev/null
    else
      printf '%s  %s\n' "$expected" "$(basename "$file")" | shasum -a 256 -c - >/dev/null
    fi
  fi
)
