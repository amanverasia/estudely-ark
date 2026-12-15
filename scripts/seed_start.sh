#!/bin/sh
# Start the Estudely Ark seeder unless it is already running (e.g. from an @reboot crontab line).
# Deployed on the seeder as start.sh by scripts/seed_deploy.sh; never hand-edit the deployed copy
# (scripts/seed_check.sh reports drift) - change this repo and re-deploy instead.
#
# Configuration, first match wins for each setting: environment > seed-local.env (next to this
# script; machine-specific settings generated on the seeder by scripts/seed_deploy.sh from
# scripts/local.env) > seed.env (next to this script; the committed release configuration:
# torrent, port, minimum free disk). SEED_TORRENT, SEED_SAVE_DIR and SEED_PORT are required:
# this script refuses to start without them rather than guessing a torrent to seed or a port
# that may belong to another service on the same machine.
set -eu
DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
cd "$DIR" || exit 1
# Environment wins over both config files (the pattern scripts/android_sync.sh uses for local.env).
_t="${SEED_TORRENT:-}" _s="${SEED_SAVE_DIR:-}" _p="${SEED_PORT:-}" _i="${SEED_INTERFACE:-}" _m="${SEED_MIN_FREE_GB:-}" _c="${SEED_CORE:-}"
[ -f seed.env ] && . ./seed.env
[ -f seed-local.env ] && . ./seed-local.env
SEED_TORRENT="${_t:-${SEED_TORRENT:-}}"
SEED_SAVE_DIR="${_s:-${SEED_SAVE_DIR:-}}"
SEED_PORT="${_p:-${SEED_PORT:-}}"
SEED_INTERFACE="${_i:-${SEED_INTERFACE:-}}"
SEED_MIN_FREE_GB="${_m:-${SEED_MIN_FREE_GB:-20}}"
SEED_CORE="${_c:-${SEED_CORE:-0}}"
_missing=""
[ -n "$SEED_TORRENT" ] || _missing="$_missing SEED_TORRENT"
[ -n "$SEED_SAVE_DIR" ] || _missing="$_missing SEED_SAVE_DIR"
[ -n "$SEED_PORT" ] || _missing="$_missing SEED_PORT"
if [ -n "$_missing" ]; then
  echo "REFUSED: missing required seeder setting(s):$_missing (set them in seed.env/seed-local.env next to this script or in the environment; see scripts/seed.env and scripts/local.env.example in the repo)" >&2
  exit 1
fi
case "$SEED_PORT" in
  *[!0-9]*) echo "REFUSED: SEED_PORT is not a number: $SEED_PORT" >&2; exit 1 ;;
esac
[ -f "$SEED_TORRENT" ] || { echo "REFUSED: torrent file not found (expected next to this script): $SEED_TORRENT" >&2; exit 1; }
# The seeder inherits this lock. A second invocation cannot race startup
# or rely on a stale PID file after the kernel reuses a PID.
exec 9>> seed.lock
if flock -n -E 75 9; then
  :
else
  status=$?
  if [ "$status" -eq 75 ]; then
    echo "already running (seed.lock held)"
    exit 0
  fi
  exit "$status"
fi

# A seeder started before the lock was introduced may still be running.
if [ -f seed.pid ] && read -r pid < seed.pid; then
  case "$pid" in
    ''|0|*[!0-9]*) ;;
    *)
      if [ "$(readlink "/proc/$pid/cwd" 2>/dev/null)" = "$DIR" ] &&
         { command_line=$(tr '\000' '\n' < "/proc/$pid/cmdline"); } 2>/dev/null; then
        case "$command_line" in
          "venv/bin/python
-I
seed.py
"*) echo "already running: $pid"; exit 0 ;;
        esac
      fi ;;
  esac
fi

# Keep one previous log once the current one reaches 10 MiB.
if [ -f seed.log ] && [ "$(wc -c < seed.log)" -ge 10485760 ]; then
  mv -f seed.log seed.log.1
fi
set -- --min-free-gb "$SEED_MIN_FREE_GB" --port "$SEED_PORT"
if [ -n "$SEED_INTERFACE" ]; then set -- "$@" --interface "$SEED_INTERFACE"; fi
if [ "$SEED_CORE" = "1" ]; then set -- "$@" --core; fi
setsid nohup nice -n 19 ionice -c 3 venv/bin/python -I seed.py "$SEED_TORRENT" "$SEED_SAVE_DIR" "$@" >> seed.log 2>&1 < /dev/null &
pid=$!
printf '%s\n' "$pid" > seed.pid
echo "started: $pid"
