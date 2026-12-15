#!/bin/sh
# Build-machine emulator helper for the Estudely Ark AVD only ("ark-test").
# Other agents run their own emulators on the same machine: every adb call here targets ark-test by serial.
#   scripts/android_emu.sh start|stop|serial|adb ARGS...|shot OUT.png
# shellcheck source=scripts/android_remote_args.sh
. "$(dirname "$0")/android_remote_args.sh"
. "$(dirname "$0")/local.env" 2>/dev/null || { echo "missing scripts/local.env (see local.env.example)" >&2; exit 1; }
W="$ARK_BUILD_HOST"; K="$ARK_SSH_KEY"
R() {
  ssh -o BatchMode=yes -i "$K" "$W" '
    ANDROID_HOME=$HOME/Android/Sdk
    ADB=$ANDROID_HOME/platform-tools/adb
    find_ark() {
      devices=$("$ADB" devices) || return
      S=
      for d in $(printf "%s\n" "$devices" | awk "NR>1 && \$2==\"device\" {print \$1}"); do
        name=$("$ADB" -s "$d" emu avd name 2>/dev/null) || continue
        name=$(printf "%s" "${name%%
*}" | tr -d "\r") || return
        if [ "$name" = ark-test ]; then
          S=$d
          return
        fi
      done
    }
    find_ark || exit $?
    A() {
      [ -n "$S" ] || { echo "ark-test not running" >&2; return 1; }
      "$ADB" -s "$S" "$@"
    }
  '"$1"
}
case "$1" in
  start) R 'if [ -n "$S" ]; then echo "already running ($S)"; else
      setsid nohup "$ANDROID_HOME/emulator/emulator" -avd ark-test -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot-save > ~/estudely-android/emulator.log 2>&1 < /dev/null &
      for i in $(seq 1 60); do
        sleep 2
        find_ark || exit $?
        [ -z "$S" ] || break
      done
      fi
      A wait-for-device || exit $?
      while :; do
        boot=$(A shell getprop sys.boot_completed) || exit $?
        [ "$(printf "%s" "$boot" | tr -d "\r")" = 1 ] && break
        sleep 2
      done
      echo "booted ($S)"' ;;
  stop) R 'if [ -n "$S" ]; then A emu kill && echo "stopped ($S)"; else echo "ark-test not running"; fi' ;;
  serial) R 'printf "%s\n" "$S"' ;;
  shot) R 'A exec-out screencap -p' > "$2" && echo "saved $2" ;;
  adb) shift; R "A$(remote_args "$@")" ;;
esac
