# Importing an existing pack from USB or SD card

Design draft, 8 Dec 2026, branch `next/android-features`. Status: proposal; no code exists yet.
Scope: the Android app (`cc.esdy.ark`) imports a signed Estudely Ark pack from a USB drive, SD card or any
folder chosen with Android's document picker. Nothing on the source is changed or deleted.

## 1. Summary and non-goals

The user plugs in a drive, picks the pack folder, and Ark finds `MANIFEST.tsv` + `.sig` (also one folder down),
verifies the signature with the key built into the app (`SshSig.releaseKey()`), never the folder's `KEYS/`, and
checks the signed list is this app's exact pack. It shows the subjects with their source sizes and what is
already on the phone, copies only the chosen ones into `LibraryEngine.packDir()` with a SHA-256 check per file,
marks complete subjects `selected` + `verified`, and reports "3 subjects imported, 1 already saved".

Non-goals: no network use; no writing, renaming or deleting on the source; no trusting a manifest or key
shipped beside the pack; no extraction; no new storage permission; no phone-to-phone sharing; no background
auto-scan; no migration between pack versions; no AI, readers, `KEYS/` or desktop-only folders (`ModuleCatalog`).

## 2. User flow

- Entry point: **Settings → Library → "Import from USB or SD card"**, after "Choose storage or move the
  library"; the empty Library also offers a shortcut. A sheet explains: "Plug in the drive or card and choose
  the folder with `MANIFEST.tsv`. Ark checks the signature with the built-in key. Nothing on the drive is
  changed." **Choose folder** opens `ACTION_OPEN_DOCUMENT_TREE` (read access only). If the picked folder has
  no manifest but exactly one immediate child has one, use that child; if several do, show a list.
- Subject sheet: one row per `ModuleCatalog.Module` in the manifest, with icon, title, source size and
  **New**, **Partly on this phone**, **On this phone, unchecked**, **Already saved** or **Missing on this
  drive**. Checkboxes, "Select all new", and a footer such as "2 subjects · 3.4 GB to copy · 12.6 GB free";
  short space disables the button.
- **Import N subjects** starts a foreground service. Progress: overall bar, "Copying Health and sanitation ·
  file 12 of 432", per-subject statuses, Cancel. Leaving is safe. Final dialog: "3 subjects imported, 1
  already saved.", plus failures or "Import cancelled. 1 subject was imported; the drive was not changed."
- Signature failure never offers "trust anyway": "This folder is not a verified Estudely Ark pack. The
  signature does not match the key built into this app. Nothing was copied."

## 3. Architecture

| Unit | Kind | Responsibility |
|---|---|---|
| `PackImport` (+ `.Source`) | new, plain Java, unit-tested | Manifest model, signature, validation, compatibility, plan, copy; `Source` has `open/size/exists` with a `File`-backed test impl |
| `SafPackSource` | new, Android | Wraps the tree URI; resolves paths through `DocumentsContract`, querying each parent directory once; never walks the whole drive |
| `ImportService` | new, FGS | Re-verifies, copies, publishes progress, cancels, handles `onTimeout`, releases the URI grant |
| `LibraryEngine` | changed | `torrentIndex()`, `importAllowed()`, `markImported(ids)`, mutual exclusion with download/move/remove |
| `MainActivity` | changed | Picker result, subject sheet, progress, summary |
| `LibraryMover.java` | changed, 1 line | Widen private `syncDirectory(File)` to package-private (`MARGIN_BYTES`, `FAT32_MAX_FILE` and `hashFile` already are) |
| `AndroidManifest.xml` | changed, 1 line | `<service android:name=".ImportService" android:exported="false" android:foregroundServiceType="dataSync" />` |

```java
final class PackImport {
    static final int MAX_MANIFEST_BYTES = 8 << 20, MAX_ENTRIES = 20_000;
    static final class Entry { final String path; final long bytes; final String sha256; }
    static final class Manifest { final byte[] bytes; final String signature; final Map<String, Entry> entries; }
    enum Status { NEW, PARTIAL, PRESENT, ALREADY_SAVED, MISSING_ON_SOURCE }
    static final class SubjectPlan { final ModuleCatalog.Module module; final List<Entry> files;
                                     Status status; long sourceBytes, missingBytes; int presentFiles; }
    static final class Summary { int imported, alreadySaved, failed; boolean cancelled; long bytes; }
    interface Source { InputStream open(String rel) throws IOException; long size(String rel) throws IOException;
                       boolean exists(String rel) throws IOException; }
    interface Sink { void markImported(Set<String> ids) throws IOException; }
    interface Progress { void subject(String id, Status s); void file(String id, String rel, long done, long total);
                         boolean cancelled(); }
    static Manifest readAndVerify(Source src, byte[] releaseKey) throws Exception;
    static void checkCompatible(Manifest m, Map<String, Long> torrentFiles) throws IOException;
    static List<SubjectPlan> plan(Manifest m, ModuleCatalog c, File packDir, Set<String> chosen) throws IOException;
    static Summary copy(Manifest m, List<SubjectPlan> plans, Source src, File packDir, long freeBytes,
                        Progress progress, Sink sink) throws IOException, InterruptedException;
}
```

`MainActivity` uses the framework `startActivityForResult` (no AndroidX): `REQUEST_IMPORT_TREE = 41`, flags
`FLAG_GRANT_READ_URI_PERMISSION | FLAG_GRANT_PERSISTABLE_URI_PERMISSION`, never `WRITE`. `ImportService.start(
Context, Uri tree, ArrayList<String> ids)` takes the persistable read grant (the service outlives the picker
task), stores the URI in pref `importTree` and releases it in `finally`; `MainActivity.onCreate` releases an
orphaned grant when `!ImportService.isRunning()`.
Data flow: picker → `SafPackSource.findRoot` → `readAndVerify` → `checkCompatible(engine.torrentIndex())` →
`plan` → sheet → `ImportService` (re-verifies) → `copy` → `engine.markImported` → summary.

## 4. Verification and copy algorithm

Steps 1–6 happen before any write to the library.

1. **Preconditions.** `engine.importAllowed()`: storage available, no move/recovery, no torrent session, no
   download service, no seeding, no library move. Otherwise stop with the existing wording ("Pause downloads
   and sharing first." / "Make the card available first.").
2. **Read once, then verify.** Read `MANIFEST.tsv` (≤ 8 MiB) and `MANIFEST.tsv.sig` (≤ 64 KiB) into memory;
   call `SshSig.verify(manifestBytes, sigText, SshSig.releaseKey(), SshSig.NAMESPACE)`. `KEYS/` is ignored
   even if present and even if it names another key. Failure stops everything; neither file is read again.
3. **Parse and validate** (after the signature): strict UTF-8, strip `\r`, skip blank/`#` lines, exactly three
   tab fields, SHA-256 as 64 lowercase hex characters, size 0…`Long.MAX_VALUE`, ≤ 20,000 entries. Paths must be
   non-empty, ≤ 1,024 bytes, with no NUL/control, no `\`, no leading `/`, no empty/`.`/`..` segment, no `:` in
   the first segment, no duplicate or case-only duplicate. A bad path means a broken build; reject the manifest.
4. **Compatibility.** Every manifest entry must be in the torrent's non-pad file map (`ti.files()`, path
   without `ti.name() + "/"`) with the same size; every non-pad torrent path except `MANIFEST.tsv`,
   `MANIFEST.tsv.sig`, `KEYS/allowed_signers` must be listed. This rejects another release or a truncated pack.
5. **Plan.** Group entries under `ModuleCatalog.Module.contains(path)`; ignore entries outside the catalog.
   Per subject, cheap `isFile()`/length tests: all files present = `ALREADY_SAVED` if also verified in prefs,
   otherwise `PRESENT` (will hash and adopt); some present = `PARTIAL`; none = `NEW`; absent/short source =
   `MISSING_ON_SOURCE`. `missingBytes` counts files without the right length.
6. **Space and confirm.** Require `missingBytes + LibraryMover.MARGIN_BYTES <= engine.allocatableBytes()`.
   On a removable target, warn if a chosen file is > `LibraryMover.FAT32_MAX_FILE` (4 GiB - 1), reusing the
   move's rule. Show the plan; nothing has been written yet.
7. **Target preparation.** Create `packDir()` if needed. An existing `MANIFEST.tsv` must be byte-identical to
   the verified bytes, otherwise stop ("different signed file list, perhaps another Ark version"). If the
   folder has files but no manifest, stop (repair first). Write `MANIFEST.tsv.sig.part` from the verified
   text, fsync, rename to `MANIFEST.tsv.sig`; then `MANIFEST.tsv.part` the same way; fsync `packDir()`.
   Signature before manifest means a crash cannot leave a manifest without its signature. Set
   `recheckDisk = true` and remove `resumeFor` before the first data file (section 7).
8. **Per file.** For each entry of a subject, in catalog order:
   - Resolve `target = new File(packDir, rel)`; reject unless its canonical path is under `packDir` and no
     parent is a symlink (defence in depth; SAF never gives us a path to concatenate). If `target` is a
     regular file of the expected length, hash it (`LibraryMover.hashFile`); matching files are done, others
     are replaced. Open the source; a provider-reported size must equal the manifest size.
   - Write `<target>.part` in the same directory (truncate stale), hashing in 1 MiB chunks and checking
     `progress.cancelled()` each chunk. A short/long read or a digest mismatch deletes the part and fails the
     subject. Otherwise `fd.sync()`, close, **read the part back** and hash it again; a mismatch deletes it
     (catches silent SD-card corruption after the write).
   - `Files.move(part, target, ATOMIC_MOVE, REPLACE_EXISTING)` in the same directory; if the file system
     refuses, delete the verified old target then rename; log it. Fsync the parent directory.
9. **Per subject.** Only after every entry is present and hashed: `engine.markImported(Collections.singleton(id))`,
    which updates `selected` and `verified`, clears `failed:<id>`, sets `progress:<id> = module.bytes`, and uses
    `SharedPreferences.Editor.commit()` so the record is durable before the summary. Files first, prefs second:
    a crash before the commit leaves valid files that the next import re-hashes and adopts.
10. **Finish.** Release the URI permission, clear `importTree`, stop foreground, show the summary. If cancelled
    before any subject and no manifest existed, best-effort delete the manifest/sig and an empty `packDir`.

**No journal is needed for v1.** `LibraryMover` needs one because it deletes the source and a crash could leave
neither copy complete. Import never deletes the source, and every destination file is absent, a discardable
`.part`, or fully hashed at its final name; the plan is rebuilt from the drive. A kill can leave completed
files unrecorded in prefs; the next import hashes them, counts them as done and adopts the subject. A
one-line `engine/import.marker` is optional for "last import was interrupted" UI, not correctness.

## 5. Failure and recovery matrix

| Event | What is on disk | Behaviour / next step |
|---|---|---|
| No manifest, or only one of the pair | Nothing written | Stop: "Choose the folder that contains MANIFEST.tsv and MANIFEST.tsv.sig." |
| Bad signature / signed by another key | Nothing written | Stop; never offer to trust it. |
| Malformed manifest, traversal path, duplicate, case collision | Nothing written | Stop and name the bad entry (path only, no source URI). |
| Valid signature but different pack / missing torrent file | Nothing written | Stop: "This folder is a different Ark release, or incomplete." |
| Library already has a different manifest | Nothing written | Stop; do not mix releases. |
| Picked folder is this library itself | Nothing written | Detect via the external-storage tree id/path and refuse; importing in place could rewrite the only copy. |
| Chosen source file missing or truncated | Nothing written for that subject | Mark `MISSING_ON_SOURCE`; user deselects it and imports others. |
| Source file hash mismatch | Current `.part` deleted; earlier subjects kept | Fail that subject; continue. Two mismatches stop with "the card may be damaged". |
| Source unplugged mid-copy | Current `.part` deleted; completed subjects committed | Stop with "The drive was removed. 1 subject was imported." Source untouched. |
| Destination full or card removed | Current `.part` deleted; completed subjects kept | Stop; free space, choose fewer subjects or reinsert the card. `storageAvailable()` blocks reading until the card returns. |
| User cancels | Current `.part` deleted; completed subjects committed | "Import cancelled. N subjects imported; the drive was not changed." |
| App killed / power loss | `.part` may remain; some subjects committed | No recovery needed. Next import deletes that plan's `.part`, hashes complete files and resumes. Never delete `.part` outside the plan: the web seed resumes its own. |
| Existing damaged target file | Old file untouched until the new part verifies | Atomic replace; if the copy fails, the old file stays. |
| Download, seed, move or remove starts during import | Import or the other action is blocked | Add `ImportService.isRunning()` to `start()`, `moveLibrary()`, `removeModule()`, `canChangeStorage()`. |
| Android's foreground-service timeout | Current `.part` deleted; completed subjects kept | `onTimeout` cancels like the Cancel button; summary explains. |

## 6. Security notes

- **Key pinning.** Trust is exactly `SshSig.releaseKey()` / `RELEASE_KEY_FINGERPRINT`; the folder's
  `KEYS/allowed_signers` is never read, even if the pack's own `KEYS/` names another key.
- **Paths and names.** Lexical validation before planning, canonical-path and symlink-parent checks at write
  time. Segments are matched against provider child lists, never concatenated into a SAF URI. `..`, absolute
  paths, backslashes, empty segments, control characters and duplicate/case-only names are rejected; exFAT is
  effectively case-insensitive.
- **TOCTOU and malicious manifests.** The manifest and signature are read once and verified in memory, and the
  destination manifest is written from those exact bytes, so a swapped source file fails its SHA-256 check.
  Bounded sizes/entry count, strict fields, and torrent size matching; extra files in the folder are ignored.
- **Source is read-only.** Only `openInputStream`, `query` and metadata calls are used; no `openOutputStream`,
  `deleteDocument`, `renameDocument` or `createDocument` on the source tree. The picker grants read access only.
- **Privacy.** Do not log full SAF URIs or document IDs; log subject ids and pack-relative paths. Release the
  persisted grant when the import ends. A cloud provider (not `com.android.externalstorage.documents`) gets a
  warning that files will be read over the network.
- **No new permissions.** No `READ_EXTERNAL_STORAGE`, `MANAGE_EXTERNAL_STORAGE` or `WRITE_EXTERNAL_STORAGE`;
  the existing `FOREGROUND_SERVICE_DATA_SYNC` covers `ImportService`.

## 7. Storage and torrent interaction

The library is `packDir() = storageRoot()/ti.name()`, normally `.../Estudely-Ark-v1.0-2026-11`. Imported
files go at the torrent's exact relative paths, so libtorrent sees its own files.

- **No live session.** Import refuses unless `!engine.isRunning()`, `!DownloadService.isRunning()`,
  `!SeedJob.isActive()`, no move and storage available. Files must not change under a live torrent
  (libtorrent4j 2.1 crashed re-checking replaced files; see `LibraryEngine`).
- **Resume data.** Before the first data file, set `recheckDisk = true` and remove `resumeFor`. On the next
  `start()`, `LibraryEngine` deletes `resume.dat` and hashes selected files from disk; otherwise resume data
  could mark imported files `IGNORE`/missing and libtorrent could re-download them. One re-check is enough.
- **Prefs.** `markImported(ids)` adds the ids to `selected` and `verified` in one `commit()` and sets
  `progress:<id>` to the module's full size, so `wanted()` is true, `deleteUnselected()` keeps imported files
  and `DownloadService` does not re-verify them. A killed import may leave files without the subject verified:
  do not mark it, leave it selected only if the user chose it; the next re-check reuses those files.
- **Removal and moves.** `removeModule` deletes imported files exactly like downloaded ones (explicit user
  action); import itself deletes only a stale `.part` it is replacing and never touches the source. Block
  moves while importing and imports while moving/recovering. On an SD-card library, source and destination
  may be the same card; SAF still copies byte-for-byte (no hardlinks) and the free-space check sees the shared
  free space.
- **`.part` ownership.** `fetchFromWebSeed` resumes `<file>.part` with Range requests. Import only deletes
  `.part` files belonging to its current plan, only while no session is running.

## 8. Test plan

**JVM (`android/app/src/test`, no native libs, no downloads).**

- `PackImportManifestTest`: real v1.0 manifest parses; comments/CRLF accepted; missing column, bad hex, duplicate
  path, `../x`, `/x`, `a/../../x`, backslash, empty segment, case collision, > 20,000 entries, > 8 MiB rejected.
- `PackImportPlanTest`: groups match `ModuleCatalog`; already-present/partial/missing bytes; compatibility
  accepts the real manifest against a map copied from the v1.0 torrent's file list, rejects a missing path,
  an extra path or a changed size.
- `PackImportCopyTest`: `Source` backed by `TemporaryFolder`; success copies bytes and marks ids; truncated
  source, wrong hash, cancellation and an injected destination error leave no `.part`, no target and an
  unchanged source; a damaged target is replaced only after the new copy verifies.
- `SshSigImportFixtureTest`: a tiny fixture `MANIFEST.tsv` + `.sig` signed by a throwaway key (public blob in
  the test, private key discarded) verifies with that key and is rejected by `SshSig.releaseKey()`.

**Instrumented (`android/app/src/androidTest`, emulator).** A `TestPackProvider` (a small `DocumentsProvider`
in the test APK) exposes the fixture; `SafPackSource` discovers the root, lists children once per directory,
opens files and reports sizes. Start `ImportService` with the provider's tree URI, wait, assert destination
files and prefs; cancel mid-copy and assert `.part` cleanup and unchanged source. A real system-picker test
stays manual because the picker UI is not reliably scriptable.

**Manual on a second machine / moto g52 with a USB-C reader.** exFAT USB stick and FAT32 SD card; import, cancel
at ~30%, unplug at ~70%, `am force-stop`, re-import; confirm no `.part` and identical source hashes. Apply the
section 5 matrix, including a different-key fixture and traversal manifest; then airplane mode, read a ZIM/PDF
and start a download to confirm no re-fetch. CI runs JVM tests only, no multi-GB pack.

## 9. Decisions (Aman, 8 Dec 2026)

1. **Version gate:** strict full-pack match.
2. **Unsigned packs:** never importable.
3. **Top-level files:** not copied; subjects only.
4. **Default selection:** nothing checked; "Select all new" covers bulk import.
5. **Entry points:** Settings and the empty Library.
6. **Read-back cost:** always hash the `.part` again before the rename.
7. **Cloud pickers:** allowed, with a warning when the provider is not external storage.
8. **Remember the drive:** the persisted grant is released when the import ends.

## 10. Estimated size

| File | Change | Lines (approx.) |
|---|---|---:|
| `PackImport.java` | new: manifest, validation, plan, copy, summary | 430 |
| `SafPackSource.java` | new: tree discovery, `DocumentsContract` index, streams | 210 |
| `ImportService.java` | new: FGS, notification, cancel, timeout, grant release | 170 |
| `MainActivity.java` | + picker, subject sheet, progress, summary | 190 |
| `LibraryEngine.java` + `LibraryMover.java` | + `torrentIndex`, `importAllowed`, `markImported`, guards; widen `syncDirectory` | 36 |
| `AndroidManifest.xml` | service entry | 1 |
| Tests + fixture | 4 JVM classes, 1 instrumented class, tiny signed fixture | 560 |
| **Total** | 8 source/manifest files + tests | **~1,600** |

Risk: **medium-high**, mostly SAF provider variability, folder discovery and long USB 2.0 copies. Data-safety
risk is low: the source is never modified, each destination file is independently hashed and atomically
renamed, and a crash costs only re-copying. No torrent, native or storage-permission changes.
