# Importing an existing pack from USB or SD card

**Status: implemented and shipped.** Drive import has been in the Android app since 2.2, with fixes in
2.2.1. This document describes the shipped code in the 2.3.1 tree; it started as a design draft and is no
longer a proposal. Release notes and test evidence:
[`PROTOTYPE-RESULTS.md`](PROTOTYPE-RESULTS.md#import-from-usb-or-sd-card-8-dec-2026) and
[`PROTOTYPE-RESULTS.md`](PROTOTYPE-RESULTS.md#221-import-and-offline-sharing-fixes-8-dec-2026).

Scope: the Android app (`cc.esdy.ark`) imports a signed Estudely Ark pack from a USB drive, SD card or any
folder Android's document picker can read. Nothing on the source is changed or deleted. Phone-to-phone
sharing reuses the same copy pipeline and is described in [`PHONE-TO-PHONE.md`](PHONE-TO-PHONE.md).

## 1. What it does

The user plugs in a drive, picks the pack folder, and Ark finds `MANIFEST.tsv` + `MANIFEST.tsv.sig` (also one
folder down), verifies the signature with the key built into the app (`SshSig.releaseKey()`), never the
folder's `KEYS/`, and checks that the signed list is this app's exact pack. It shows the subjects with their
source sizes and what is already on the phone, copies only the chosen ones into `LibraryEngine.packDir()`
with a SHA-256 check per file, marks complete subjects `selected` + `verified`, and reports "3 subjects
imported, 1 already saved".

Non-goals, still true: no writing, renaming or deleting on the source; no trusting a manifest or key shipped
beside the pack; no extraction; no new storage permission; no background auto-scan; no migration between pack
versions; no AI, readers, `KEYS/` or desktop-only folders (`ModuleCatalog`). Top-level pack files are not
copied, only subjects. A cloud folder is allowed when the user picks one (with a warning); a normal USB/SD
import uses no network.

## 2. How the user triggers it

- **Entry points:** Settings → "Import from a drive" → **Import from USB or SD card**, and the same button on
  an empty Library (when storage is available). Both call `LibraryTransfers.startImportPicker()`.
- **Picker:** `ACTION_OPEN_DOCUMENT_TREE` with `FLAG_GRANT_READ_URI_PERMISSION |
  FLAG_GRANT_PERSISTABLE_URI_PERMISSION`, never write access. The activity takes a persistable read grant
  when the provider offers one.
- **Finding the pack:** `SafPackSource.packRoots()` accepts the picked folder if it holds `MANIFEST.tsv`,
  otherwise the immediate child folders that do. No candidate → "No pack found"; several → "Which folder
  holds the pack?"; one → inspect it.
- **Inspection:** `PackImport.readAndVerify()` with the built-in key, `checkCompatible()` against the
  bundled torrent, then `plan()`. A failure shows "This folder is not a verified Ark pack" with the reason
  and copies nothing.
- **Subject sheet** (`LibraryTransfers.showImportSheet`): one checkbox per subject with its title, source size
  and status ("new", "partly on this phone", "on this phone, not checked yet", "already saved"). Subjects
  missing on the source are not listed; already saved ones are listed disabled. **Select all new** checks
  the new ones. Nothing is checked by default. The footer reads "N subjects · X to copy · Y free".
- **Import:** `startImport()` checks `missingBytes + LibraryMover.MARGIN_BYTES` against
  `engine.allocatableBytes()` and shows "Not enough space" if short. Otherwise it starts `ImportService`.
- **While it runs:** the Library card shows "Importing from your drive", a progress bar, the current file
  and percent, and **Cancel import**; the notification has a Cancel action too. Leaving the screen is safe.
- **Finish:** the summary dialog says "N subjects imported, M already saved, F failed." or, after Cancel,
  "Import cancelled. N subject(s) was/were imported; the drive was not changed."

## 3. Architecture as shipped

| Unit | Kind | Responsibility |
|---|---|---|
| [`PackImport`](../android/app/src/main/java/cc/esdy/ark/PackImport.java) | pure Java, JVM-tested | Manifest reading and signature check, strict parsing and path validation, torrent compatibility, planning and copying; `Source`, `Sink`, `Progress`, `Status`, `SubjectPlan`, `Summary`, `HashMismatchException` |
| [`SafPackSource`](../android/app/src/main/java/cc/esdy/ark/SafPackSource.java) | Android | `PackImport.Source` over the picked tree: `packRoots`, `displayName`, one cached child listing per folder, paths resolved segment by segment, read-only streams, `isLocal` for the cloud warning |
| [`ImportService`](../android/app/src/main/java/cc/esdy/ark/ImportService.java) | foreground service (`dataSync`) | Re-verifies and copies on a worker thread, publishes progress through static fields, handles Cancel and `onTimeout`, releases the persisted URI grant; `startNearby` takes ownership of a paired phone connection |
| [`LibraryEngine`](../android/app/src/main/java/cc/esdy/ark/LibraryEngine.java) | changed | `torrentIndex()`, `importAllowed()`, `markImported()`; guards in `start()`, `moveLibrary()` and `removeModule()`; `recheckLibrary()` behind "Check my library again" |
| [`MainActivity`](../android/app/src/main/java/cc/esdy/ark/MainActivity.java) | changed | Forwards picker results and lifecycle events; shows import progress |
| [`LibraryTransfers`](../android/app/src/main/java/cc/esdy/ark/LibraryTransfers.java) | changed | Root chooser, subject sheet, space check, summary dialog and share/receive sheets |
| [`LibraryMover`](../android/app/src/main/java/cc/esdy/ark/LibraryMover.java) | changed | `hashFile`, `syncDirectory` (package-private), `MARGIN_BYTES`, `FAT32_MAX_FILE` shared with the move |
| `AndroidManifest.xml` | changed | `.ImportService` and `.PackServerService` declared as `dataSync` foreground services; no storage permissions |

Data flow: picker → `SafPackSource.packRoots` → `readAndVerify` → `checkCompatible(engine.torrentIndex())`
→ `plan` → sheet → `ImportService` (re-verifies) → `copy` → `engine.markImported` → summary.

## 4. Verification and copy

1. **Gate.** `LibraryEngine.importAllowed()` is true only when storage is available, no torrent session,
   `DownloadService` or `SeedJob` is running, and no other import is running. `startImportPicker()` also
   refuses while an import runs; the Settings button is disabled while a download runs or a library move is
   in progress. `LibraryEngine.start()`, `moveLibrary()` and `removeModule()` refuse while
   `ImportService.isRunning()`.
2. **Read once, then verify.** `MANIFEST.tsv` (≤ 8 MiB) and `MANIFEST.tsv.sig` (≤ 64 KiB) are read into
   memory and checked with `SshSig.verify(bytes, sig, SshSig.releaseKey(), SshSig.NAMESPACE)`. `KEYS/` is
   never read.
3. **Parse and validate.** Strict UTF-8 (an optional BOM is stripped), `\r` stripped, blank and `#` lines
   skipped, exactly three tab fields, size ≥ 0, SHA-256 as 64 lowercase hex characters, at most 20,000
   entries. Paths must be non-empty, ≤ 1,024 bytes, without control characters, `\` or a leading `/`, and
   without empty, `.` or `..` segments, a drive letter in the first segment, or duplicate/case-only
   duplicate names. An empty manifest is rejected.
4. **Compatibility.** Every manifest entry must exist in the torrent's non-pad file map with the same size,
   and every non-pad torrent path except `MANIFEST.tsv`, `MANIFEST.tsv.sig` and `KEYS/allowed_signers` must
   be listed. This rejects another release or a truncated pack.
5. **Plan.** Entries are grouped by `ModuleCatalog.Module.contains()`. Per subject, files already present
   with the exact length are counted; the rest are `missingBytes`. A missing or short source file makes the
   subject `MISSING_ON_SOURCE`. All present → `ALREADY_SAVED` if verified in prefs, else `PRESENT`; some →
   `PARTIAL`; none → `NEW`.
6. **Space.** Checked when Import is pressed, not when the sheet opens: `missingBytes +
   LibraryMover.MARGIN_BYTES <= engine.allocatableBytes()`.
7. **Per file** (`PackImport.copyFile()`):
   - The target must stay under `packDir()` after canonicalisation, with no symlinked parent
     (`checkContained`).
   - A target with the right length and SHA-256 is reused and counted as done.
   - Otherwise the source must exist and report the manifest size. The file is written to
     `<target>.part` in 1 MiB chunks, hashing as it goes and checking cancellation each chunk, then
     `fd.sync()`.
   - The digest must match the manifest; the `.part` is then read back and hashed again (silent card
     corruption). Only then is it renamed over the target (`ATOMIC_MOVE`, or delete + rename if the
     filesystem refuses) and the parent directory synced. Any failure deletes the `.part`.
8. **Per subject.** After its files, `MANIFEST.tsv` and `MANIFEST.tsv.sig` are written atomically from the
   verified bytes, then `engine.markImported(id)` adds the id to `selected` and `verified`, clears
   `failed:<id>`, sets `progress:<id>` to the module size and uses `commit()`. Files first, prefs second:
   a crash can leave valid files that the next import adopts by hash.
9. **Finish.** The summary is stored, the persisted URI grant is released, `importTree` is cleared and the
   foreground service stops.
10. **Stopping rules.** Two hash mismatches abort the whole import ("the drive may be damaged"); another
    I/O error fails that subject and continues with the next; Cancel deletes the current `.part`, keeps
    completed subjects and reports the cancelled summary.

No journal is needed: the source is never deleted, and every destination file is absent, a discardable
`.part`, or fully hashed at its final name. A killed import is recovered by importing again: stale parts are
truncated and complete files are adopted by hash.

## 5. Failure behaviour

| Event | What the shipped code does |
|---|---|
| No manifest, or only one of the pair | "No pack found" or the verification dialog; nothing written |
| Bad signature / signed by another key | Verification dialog; never offers to trust it |
| Malformed manifest, traversal path, duplicate, case collision | Verification dialog naming the problem; nothing written |
| Valid signature but different pack / missing torrent file | `checkCompatible` rejects it with "This folder is a different Ark release" or "This folder is incomplete" |
| Source subject missing or truncated before the sheet | `MISSING_ON_SOURCE`; the subject is not listed |
| Source file hash mismatch | Current `.part` deleted, that subject fails; two mismatches stop the import |
| Source unplugged mid-copy | The current subject fails; the copy loop continues and remaining subjects fail too; completed subjects stay; the summary counts the failures |
| Destination full or card removed | Same per-subject failure; space was checked when Import was pressed |
| User cancels | Current `.part` deleted, completed subjects kept, cancelled summary |
| App killed / power loss | No journal; the next import truncates that file's `.part` and adopts complete targets by hash |
| Existing damaged target file | Kept until the new copy verifies, then replaced atomically |
| Android foreground-service timeout | `ImportService.onTimeout()` requests Cancel |
| Torrent start, library move or subject removal during import | `LibraryEngine.start()`, `moveLibrary()` and `removeModule()` refuse while the import runs |

## 6. Security notes

- **Key pinning.** Trust is exactly `SshSig.releaseKey()` / `RELEASE_KEY_FINGERPRINT`; the folder's
  `KEYS/allowed_signers` is never read.
- **Paths and names.** Lexical validation before planning, canonical-path and symlink-parent checks at write
  time. Manifest paths are matched segment by segment against provider child lists, never concatenated into
  a SAF URI.
- **TOCTOU and malicious manifests.** The manifest and signature are read once and verified in memory, and
  the library copy is written from those exact bytes, so a swapped source file fails its SHA-256 check.
  Sizes are bounded and the signed list must match the bundled torrent.
- **Source is read-only.** `SafPackSource` only uses `query`, `openInputStream` and metadata; there is no
  `openOutputStream`, `deleteDocument`, `renameDocument` or `createDocument` on the source tree.
- **Privacy.** The code does not log SAF URIs or document ids; errors name pack-relative paths. The
  persisted grant is released when the import ends. A non-external-storage provider gets the cloud warning.
- **No new permissions.** No `READ_EXTERNAL_STORAGE`, `MANAGE_EXTERNAL_STORAGE` or
  `WRITE_EXTERNAL_STORAGE`; `FOREGROUND_SERVICE_DATA_SYNC` covers `ImportService`.

## 7. Storage and torrent interaction

The library is `packDir() = storageRoot()/ti.name()`. Imported files go at the torrent's exact relative
paths, so libtorrent sees its own files.

- **No live session.** `importAllowed()` refuses while the torrent session, downloads, seeding or another
  import is active.
- **Prefs.** `markImported(ids)` updates `selected`, `verified`, `progress:<id>` and `failed:<id>` in one
  `commit()`, so `wanted()` is true and `deleteUnselected()` keeps imported files.
- **Resume data.** Before copying, the import worker commits `recheckDisk=true` and removes
  `resumeFor`. This forces the next torrent start to check disk even after a partial import or
  a repair that leaves the selection unchanged. An unsuccessful commit stops the import.
- **Removal and moves.** `removeModule` deletes imported files like downloaded ones (an explicit user
  action); import itself never touches the source. A library move is refused while importing.
- **`.part` ownership.** The web seed resumes `<file>.part` with Range requests. Import only truncates or
  deletes `.part` files for the files in its current plan, and only while no torrent session is running.

## 8. Tests and verification

All Android tests are JVM unit tests in
[`android/app/src/test/java/cc/esdy/ark`](../android/app/src/test/java/cc/esdy/ark); there is no
`android/app/src/androidTest` in the tree.

| Test | Covers |
|---|---|
| [`PackImportManifestTest`](../android/app/src/test/java/cc/esdy/ark/PackImportManifestTest.java) | Good manifest with comments, blank lines, CRLF and BOM; rejects wrong field count, bad/negative/uppercase size and hex, duplicate and case-only paths, empty/absolute/backslash/`..`/empty-segment/control/drive-letter paths, more than 20,000 entries, invalid UTF-8 and an empty manifest |
| [`PackImportPlanTest`](../android/app/src/test/java/cc/esdy/ark/PackImportPlanTest.java) | Grouping by subject, NEW/PARTIAL/PRESENT/ALREADY_SAVED/MISSING_ON_SOURCE, missing bytes, compatibility accepts the real map and rejects a missing path, an extra path or a changed size |
| [`PackImportCopyTest`](../android/app/src/test/java/cc/esdy/ark/PackImportCopyTest.java) | Success and `markImported`; truncated source, wrong hash, two mismatches, cancellation and destination errors leave no `.part`/target and keep the source; damaged target replaced only after verification; failed or cancelled import writes no manifest files; an imported pack is served immediately by `PackServer` |
| [`SshSigImportFixtureTest`](../android/app/src/test/java/cc/esdy/ark/SshSigImportFixtureTest.java) | A fixture signed by a throwaway key verifies with that key and is rejected by the release key |
| [`SafPackSourceTest`](../android/app/src/test/java/cc/esdy/ark/SafPackSourceTest.java) | Last path segment of child and root document ids |
| [`SshSigTest`](../android/app/src/test/java/cc/esdy/ark/SshSigTest.java) | The built-in key has the release fingerprint; the real manifest verifies; a changed manifest/signature byte, another key or the wrong namespace fails |

Test resources `MANIFEST.tsv` and `MANIFEST.tsv.sig` are the real signed manifest. Emulator checks recorded
in [`PROTOTYPE-RESULTS.md`](PROTOTYPE-RESULTS.md#221-import-and-offline-sharing-fixes-8-dec-2026) cover the
wrapper-folder discovery, rejection of an unsigned pack, a 111 MB subject import, and the 2.2.1 fixes. CI
(`.github/workflows/android-test.yml`) runs `./gradlew testDebugUnitTest lintDebug`; it does not run a
multi-GB pack.

## 9. Design decisions (8 Dec 2026)

1. **Version gate:** strict full-pack match.
2. **Unsigned packs:** never importable.
3. **Top-level files:** not copied; subjects only.
4. **Default selection:** nothing checked; "Select all new" covers bulk import.
5. **Entry points:** Settings and the empty Library.
6. **Read-back cost:** always hash the `.part` again before the rename.
7. **Cloud pickers:** allowed, with a warning when the provider is not external storage.
8. **Remember the drive:** the persisted grant is released when the import ends.

## 10. Where the shipped code differs from the design

- No instrumented `androidTest` suite or `TestPackProvider` was built; the JVM tests plus the emulator
  checks above are the evidence.
- The subject sheet hides `MISSING_ON_SOURCE` subjects instead of listing them for the user to deselect.
- The space check runs when Import is pressed; the button is not disabled when space is short.
- A picked folder that is the library itself is not detected or refused.
- An existing different `MANIFEST.tsv` in the library is not refused: the verified manifest and signature
  are written atomically after each successful subject.
- The specific design messages for an unplugged drive or a removed card are not implemented; those errors
  are counted as failed subjects in the summary.
- There is no `canChangeStorage()` guard; the guards that exist are in `start()`, `moveLibrary()` and
  `removeModule()`.
- A drive import is not blocked while phone-to-phone sharing is running (`importAllowed()` does not check
  `PackServerService`), although the receive flow is disabled while this phone shares.
