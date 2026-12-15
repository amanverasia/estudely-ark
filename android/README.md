# Android checks

From `android/`, use JDK 21 and Android SDK 36. `./gradlew testDebugUnitTest lintDebug
assembleDebug assembleDebugAndroidTest` runs the JVM tests and lint and builds both debug APKs.
CI compiles the instrumentation APK; the device checks below run separately.

## Languages

The interface follows the phone's language, with English as the fallback. On Android 13
and newer, choose English or Hindi for Ark under **Settings → Apps → Estudely Ark → Language**.
This changes app controls and notifications; books, archive titles and the offline map
use the content in the pack. Keep `values/strings.xml` and `values-hi/strings.xml` in sync,
including numbered format arguments and quantity forms.

For a manual check on an API 33+ emulator, use `adb shell cmd locale set-app-locales
cc.esdy.ark.debug --locales hi`. Check the subject list, the progress label for a queued
download, the search results count, and the PDF page counter. Repeat the command without
`--locales hi` to restore the device language.

## Offline emulator checks

Use a fresh, disposable emulator (API 29+ for the SAF check). Turn off Wi-Fi and mobile data.
The runner checks the debug app has no scheduled work, uses a temporary library, and exercises
real libtorrent start, resume and selection changes, job constraints, the notification action,
drive grants, a rejected loopback import, a wrapper folder with opaque IDs, a map tile request,
and a generated two-page PDF with a nested outline and one blank page.
It requires no pack download.

```sh
export ANDROID_SERIAL=emulator-PORT  # replace with the disposable emulator's serial
adb emu avd name
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm grant cc.esdy.ark.debug android.permission.POST_NOTIFICATIONS
```

Optionally include native search, cancellation and re-use of the same archive by supplying
a local Python Docs ZIM. The runner prints `SKIP` for this check if the file is absent.

```sh
adb shell -T 'run-as cc.esdy.ark.debug sh -c "cat > cache/ark-test.zim"' < /path/to/python-docs.zim
```

Run the instrumented checks. Success ends with `INSTRUMENTATION_CODE: -1`; a failure prints
the exception and returns code `0`. The adb process exit status alone does not indicate success.

```sh
adb shell am instrument -w -r cc.esdy.ark.debug.test/cc.esdy.ark.ArkInstrumentation
adb shell run-as cc.esdy.ark.debug rm -f cache/ark-test.zim
```
