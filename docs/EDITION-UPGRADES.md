# Reusing files from a signed Ark edition

**Android 3.0 targets the existing v1 pack.** There is only one published pack. This works today
with a complete or partial copy of that pack, including a single book alongside the original signed
file list. When an app release targets a later pack, it can reuse byte-identical files from an older
one even if they moved. Choosing a folder never chooses an update, a signing key or a torrent.

## On a phone

1. Pause downloads and stop sharing. Open **Settings → Reuse an Ark edition**. Choose the folder
   that directly contains `MANIFEST.tsv` and `MANIFEST.tsv.sig`, on the phone, USB or SD card.
   Ark requests temporary read access through Android's local storage provider. The original is
   never written to or deleted.
2. Check the source and destination. The short codes are prefixes of the SHA-256 of each signed
   list, independent of the folder name. **See file changes** includes desktop files. The picker
   below it offers only matching phone books not already saved, plus the India map if **all** its
   files match. No items are selected by default.
3. Choose items and review the paths, estimated extra space and available storage. **Verify and
   add** checks the contents before making the whole selection ready. Keep this screen open.
   No network transfer is started. For other books, use the normal catalogue or another signed copy.
4. To resume after cancellation, disconnection or restart, reconnect the drive and select the
   folder and items again. Finished files are checked again; an interrupted file starts over.
   **Clear temporary copies** discards staging for this target only. It does not remove installed
   files. If an existing library file conflicts, Ark stops rather than overwriting it. Check the
   library or repair the affected download before retrying.

## Verification and accounting

`EditionPlan` opens **both** lists through `PackImport.readAndVerify`, using the app's Ed25519
key and `estudely-ark` SSHSIG namespace. It never reads keys from a drive. The destination list
and signature are bundled assets. Their exact digests and lengths must match the app pins and
torrent metadata, and `PackImport.checkCompatible` checks the complete target path/size index.
A signature alone does not authorize switching the target. A future target release must change
the torrent, signed assets and pins together and recheck the catalogue.

For v1, the checked-in `MANIFEST.tsv` (167,895 bytes) and `MANIFEST.tsv.sig` (306 bytes) were
measured locally. Both lengths and independently calculated BEP 52 file roots matched the bundled
torrent's v2 file tree. Repeat that check when changing the pins.

The content identity is `(bytes, SHA-256)`. A matching original path takes precedence; otherwise
the first available signed source row with that identity is used. The preview checks existence and
provider-reported size where known. A matching length is provisional until the actual hash check.
Each target row contributes its exact signed byte count to one of these totals:

| Preview | Meaning |
| --- | --- |
| Same path | Candidate bytes at the same signed path |
| Renamed | Candidate bytes under a different signed path |
| Changed | Same path in the old list, different identity, no available matching copy |
| New or missing | Other target files without an available matching copy, including absent or truncated files on a partial drive |

**Retired** is a separate sum of old rows whose paths and identities are both absent from the
target. It is not space recovered. Repeated content is counted per output path; there are no hard
links. These are file-level totals, not BitTorrent piece or network-traffic estimates.

For the selection, include the target manifest and signature once. The peak **additional** free
space estimate is the sum of output lengths not already present at the expected length in the
library or staging, plus the library's 200,000,000-byte reserve. This is a conservative allowance
for other work and filesystem overhead, not a guarantee of allocation. The old copy stays in place.
The temporary file becomes the staged file and then the destination by same-volume renames; there
is no second complete copy on the destination. Android checks usable bytes again before writing
and conservatively limits new files on removable cards to less than 4 GiB.

## Publication and recovery

`EditionActivity` uses the same exclusive admission as drive imports. It checks `importAllowed()`
and reserves the library while holding the engine monitor. `ImportService.isRunning()` includes
the reservation, so torrent work, sharing, rechecks, moves, removals and other imports cannot
start during the transfer. The review dialog holds no lock. Confirmation requires new admission,
the same storage root, the same signed source list and unchanged local/staged file locations.

1. `prepareImport()` durably invalidates stale torrent resume data. `EditionStager` works inside
   `.ark-edition-<target manifest SHA-256>` in the app's pack directory. This private staging
   directory follows a storage move. Its paths are outside the catalogued and shared file allowlists.
2. Copy to `copy.part` using the signed length as a hard bound. Reject short, extra or wrong-hash
   data. Sync the file, atomically rename it to `<SHA-256 of UTF-8 target path>.ready` and sync
   the directory. The two metadata files come from the verified destination assets.
3. Before publishing any new path, read back **all** selected outputs, including existing library
   files and files staged on an earlier run, checking lengths and SHA-256 against the target.
   A bad staging entry is discarded; a conflicting library file is kept. Reject links and non-regular
   files. Cancellation is cooperative through this phase.
4. Atomically rename each new file into a **vacant** destination and sync the directories. Fail
   closed if atomic moves or sync are unavailable. `commitEdition(ids)` publishes the selected
   and verified IDs in a single durable library preference edit. That edit is the **logical**
   commit. There is no multi-file filesystem transaction or change of library root.

The signed destination list and the files themselves are the recovery record. Before publication
a crash leaves at most temporary data. Between renames or before the preference edit it can also
leave complete, unselected target files. Reopening and reviewing adopts them only after hashing
them again. The next torrent session must recheck disk. There is no automatic restart, permanent
drive grant or unattended cleanup of the original. A failed preference write is reported; review
again after reopening the app.

### Reading references

**Book name changes** stores local hints for copied books only. Each row contains these tab-separated
fields: source manifest SHA-256, target manifest SHA-256, old relative path, new relative path,
byte count and file SHA-256. A hint requires identical bytes, the same reader type, disappearance
of the old path and exactly one destination with that identity. This preserves a way to find the
same ZIM entry or PDF page without guessing by title, date or filename. The original bookmarks,
notes, lists, page positions and history stay intact. Hints are informational, saved separately
after the library commit; they do not authorize opening an unverified file or silently migrate
annotations to changed content.

## Desktop compatibility

The comparison uses the existing signed TSV and SSHSIG formats. No new pack format or patch
server is required. A desktop implementation can use the same identity, byte totals and hint rows:

1. Pin the intended destination from trusted release metadata independently of the source. Verify
   both lists against the trusted release key. Stop writers and refuse links, path aliases and
   names that collide on the destination filesystem.
2. Build a **separate, version-named** destination beside the old edition. Copy matching selections
   with the checks above. Obtain changed or missing files from the target release separately,
   verify them against its list and restore executable bits from the trusted target packaging.
   Keep incomplete selections explicitly incomplete. Do not hard-link mutable torrent files.
3. After syncing and checking the complete chosen set, publish by a same-volume atomic directory
   rename to an unused name, or switch a small durable active-edition pointer. Resume by verifying
   staged files against that same target. Keep the old folder until the owner explicitly removes it.

This is a desktop integration design, not a shipped desktop updater. The Android path handles
whole files, not binary deltas inside changed ZIMs or PDFs. `EditionUpgradeTest` generates two tiny
signed editions with an in-memory test key and covers signature and target mismatches, partial
drives, renames, space, corruption, cancellation, recovery and preservation of existing data. That
fixture is not evidence of a second public release or physical SD-card testing.
