# Android checks

From `android/`, use JDK 21 and Android SDK 36. `./gradlew testDebugUnitTest lintDebug
assembleDebug assembleDebugAndroidTest` runs the JVM tests and lint and builds both debug APKs.
CI compiles the instrumentation APK; the device checks below run separately.

## Languages

The interface follows the phone's language, with English as the fallback. On Android 13
and newer, choose English or Hindi for Ark under **Settings → Apps → Estudely Ark → Language**.
This changes app controls and notifications; books, archive titles and the offline map
use the content in the pack. Keep the string and plural resources in `values/` and `values-hi/`
in sync, including numbered format arguments and quantity forms.

For a manual check on an API 33+ emulator, use `adb shell cmd locale set-app-locales
cc.esdy.ark.debug --locales hi`. Check the subject list, the progress label for a queued
download, the search results count, and the PDF page counter. Repeat the command without
`--locales hi` to restore the device language.

## Offline emulator checks

Use a fresh, disposable emulator (API 29+ for the SAF check). Turn off Wi-Fi and mobile data.
The runner checks the debug app has no scheduled work, uses a temporary library, and exercises
real libtorrent start, resume and changes between subject and book selections, job constraints, the notification action,
drive grants, a rejected loopback import, a wrapper folder with opaque IDs, a map tile request,
a generated two-page PDF with a nested outline and one blank page, and private notes, lists,
highlights and deletion. It also restores study progress and notes with a missing book, and
tries English and Hindi speech. With both fixtures it also checks mixed title/article results,
missing files, the download notification destination, blocked Resume and Resume all during
a recheck, and Quick Find scope and restoration while the readable library changes. With
enough space in the app's external cache it moves the temporary pack there and back to
test an article link from before the move. The report
distinguishes completed speech from a missing offline voice.
It requires no pack download.

```sh
export ANDROID_SERIAL=emulator-PORT  # replace with the disposable emulator's serial
adb emu avd name
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm grant cc.esdy.ark.debug android.permission.POST_NOTIFICATIONS
```

Optionally include native search, cancellation and re-use of the same archive by supplying
a local Python Docs ZIM. Use `devdocs_en_python_2026-10.zim` from the v1 pack to also test signed
verification, cancelling a full Computing upgrade, detection of same-length corruption, and removal.
Supply *Where There Is No Doctor* chapter 1 as well for the browser room, interrupted HTTP
copy, readiness, Quick Find title and article results, and bilingual Ask Ark checks.
The runner reports `SKIP` for missing fixtures.

```sh
adb shell -T 'run-as cc.esdy.ark.debug sh -c "cat > cache/ark-test.zim"' < /path/to/python-docs.zim
adb shell -T 'run-as cc.esdy.ark.debug sh -c "cat > cache/ark-test.pdf"' < /path/to/en_wtnd_2025_01.pdf
```

Run the instrumented checks. Success ends with `INSTRUMENTATION_CODE: -1`; a failure prints
the exception and returns code `0`. The adb process exit status alone does not indicate success.

```sh
adb shell am instrument -w -r cc.esdy.ark.debug.test/cc.esdy.ark.ArkInstrumentation
adb shell run-as cc.esdy.ark.debug rm -f cache/ark-test.zim cache/ark-test.pdf
```

## Quick Find, catalogue and saved reading checks

On an empty shelf with no network, **Browse books** should show 483 choices from the v1 torrent:
450 chapter or book PDFs, 32 ZIM archives and one India map with all its viewer files.

- Start on **Search**. With no saved books, submitting `python` should open the offline
  catalogue with that query. Return and check **Recent searches**, **Clear** and **Undo**.
- With the two signed fixtures above, `python` should return the saved book and articles;
  `doctor` should show only the saved chapter under **My books**. Switch to **Ask Ark**,
  ask `local traditions`, and open the passage on page 2. Check that the question never
  appears in **Recent searches**. See [Ask Ark](../docs/ASK-ARK.md) for scope and limits.
- Scope that question to the Doctor chapter. Clear it or go Back, ask `asyncio`, and
  check the Python citation appears. On ordinary search, scroll to the end of `python`,
  change the theme, then open an article and go Back. Check the result position each time.
- Open **Tools** over a scrolled article or PDF. Dismiss with Back, the close button,
  a downward swipe on the handle or a tap outside. Check the position is preserved.
  Check the offline count, **Library** and **Downloads** with each theme, including
  landscape and large text. **Map** should open the map if saved or let you review an
  unsaved download before starting it.
- Edit a study card, open its source, then cancel **Tools → Nearby**. Back should
  return to the unsaved edits. From a reader, jump between bookmarked pages several
  times. One Back should leave the reader rather than retracing every jump.
- In **Starter kits**, try Python + Git + SQLite with a 7 MB limit. The preview keeps Python and
  Git, skips SQLite, and reserves space for the signed file list once. Adjust the picks, rotate,
  and check **Review** shows exact content bytes. Only **Download** queues the choices.
- Save one book, start its whole subject, then pause it. Cancel the full download under **Manage
  library storage**. The saved book should still open and be available to offer on its own in
  **Nearby library**.
- Select text in an article or in **Select page text** on a PDF and tap **Highlight**. Open
  **Bookmarks** from the header and use the pencil to add a note or assign both places to a list.
  Reopen both offline after restarting or moving the library. PDF highlights appear in the text
  view. Pages without a text layer still support bookmarks and notes.
- Clear history and reset PDF positions; the bookmarks should remain. Remove a book or disconnect
  the card; the saved place should explain how to recover and still allow editing or deletion.
