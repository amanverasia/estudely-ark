#!/bin/sh
# Build and signing must read the same remote workspace.
android_build_dir() {
  case "${ARK_BUILD_SUFFIX:-}" in
    *[!a-zA-Z0-9_-]*) echo "invalid ARK_BUILD_SUFFIX" >&2; return 1 ;;
  esac
  printf 'estudely-ark-android%s\n' "${ARK_BUILD_SUFFIX:+-$ARK_BUILD_SUFFIX}"
}

# OpenSSH passes a command string to the remote shell. Quote each argument,
# including empty strings, literal newlines, and single quotes.
remote_args() {
  for arg do
    printf " '"
    while :; do
      case "$arg" in
        *"'"*)
          printf "%s'\\\\''" "${arg%%\'*}"
          arg=${arg#*\'}
          ;;
        *) printf "%s'" "$arg"; break ;;
      esac
    done
  done
}
