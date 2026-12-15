#!/bin/sh
# Copy android/ from this repo to the build machine (the source of truth stays in the repo), then run a Gradle task there.
#   scripts/android_sync.sh [--allow-dirty] [gradle args...]     e.g. scripts/android_sync.sh assembleDebug
# Release tasks (*Release* / *release*, or ARK_REQUIRE_CLEAN=1) refuse a dirty git working tree by default
# so release APKs always match committed HEAD (pass --allow-dirty or ARK_ALLOW_DIRTY=1 to override).
# Another build machine: set ARK_BUILD_HOST and adjust ARK_BUILD_JDK and ARK_BUILD_SDK as needed.
# Gradle defaults to the project's pinned wrapper. Set ARK_BUILD_GRADLE to opt into another executable.
# Set ARK_BUILD_SUFFIX to isolate a build. Use the same label when running sign_apk.sh.
# Environment settings take precedence over scripts/local.env.
set -e
cd "$(dirname "$0")/.."
ALLOW_DIRTY="${ARK_ALLOW_DIRTY:-0}"
case "${1:-}" in
  -h|--help) echo "usage: scripts/android_sync.sh [--allow-dirty] [gradle args...]"; exit 0 ;;
esac
if [ "${1:-}" = "--allow-dirty" ]; then
  ALLOW_DIRTY=1
  shift
fi
NEED_CLEAN="${ARK_REQUIRE_CLEAN:-0}"
for _arg in "$@"; do
  case "$_arg" in
    *Release*|*release*) NEED_CLEAN=1 ;;
  esac
done
if [ "$NEED_CLEAN" = "1" ] && git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  DIRTY=$(git status --porcelain)
  if [ -n "$DIRTY" ]; then
    if [ "$ALLOW_DIRTY" = "1" ]; then
      echo "WARNING: running release task from dirty working tree at $(git rev-parse --short HEAD)" >&2
    else
      echo "REFUSED: working tree has uncommitted changes; commit or stash them before a release build (or pass --allow-dirty / ARK_ALLOW_DIRTY=1):" >&2
      printf '%s
' "$DIRTY" >&2
      exit 1
    fi
  fi
fi
_h="${ARK_BUILD_HOST:-}" _j="${ARK_BUILD_JDK:-}" _s="${ARK_BUILD_SDK:-}" _g="${ARK_BUILD_GRADLE:-}"
# shellcheck source=scripts/android_remote_args.sh
. "$(dirname "$0")/android_remote_args.sh"
. "$(dirname "$0")/local.env" 2>/dev/null || { echo "missing scripts/local.env (see local.env.example)" >&2; exit 1; }
W="${_h:-$ARK_BUILD_HOST}"; K="$ARK_SSH_KEY"
# Defaults are literal $HOME paths, expanded by the build machine's shell (not this Mac's).
JDK="${_j:-${ARK_BUILD_JDK:-\$HOME/estudely-android/jdk}}"; SDK="${_s:-${ARK_BUILD_SDK:-\$HOME/Android/Sdk}}"
GRADLE="${_g:-${ARK_BUILD_GRADLE:-./gradlew}}"
# --delete removes obsolete sources. Preserve generated build directories for
# incremental debug work, and let Gradle remove them before a release build.
dir=$(android_build_dir)
rsync -a --checksum --delete --exclude '/.gradle/' --exclude '/local.properties' \
  --exclude '/build/' --exclude '/app/build/' \
  -e "ssh -o BatchMode=yes -i$(remote_args "$K")" android/ "$W:$dir/"
[ $# -eq 0 ] && exit 0
if [ "$NEED_CLEAN" = 1 ]; then set -- clean "$@"; fi
# Preserve literal $HOME for the remote shell.
# shellcheck disable=SC2016
remote_path() {
  case "$1" in
    '$HOME'|'$HOME/'*)
      suffix=$(remote_args "${1#\$HOME}")
      printf '%s%s' '"$HOME"' "${suffix# }"
      ;;
    *)
      path=$(remote_args "$1")
      printf '%s' "${path# }"
      ;;
  esac
}
ssh -o BatchMode=yes -i "$K" "$W" "cd ~/$dir &&
  export JAVA_HOME=$(remote_path "$JDK") ANDROID_HOME=$(remote_path "$SDK") &&
  { printf 'sdk.dir=%s\\n' \"\$ANDROID_HOME\" | cmp -s - local.properties ||
    printf 'sdk.dir=%s\\n' \"\$ANDROID_HOME\" > local.properties; } &&
  $(remote_path "$GRADLE")$(remote_args --console=plain -q "$@")"
