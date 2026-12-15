# Building the pack when the only large disk is exFAT

> **Build, sign and create the torrent only on an internal disk.** Downloads and the
> build output must be on the same hardlink-capable filesystem (APFS, ext4 or NTFS).
> An external exFAT disk is for storing a finished, verified pack — never a build,
> signing or torrent workspace. This page explains what breaks on exFAT, the
> preflight check to run first, and the safe procedures for building and for
> archiving a finished pack onto an external disk. Release steps themselves are in
> [DESKTOP-RELEASE.md](DESKTOP-RELEASE.md).

## What breaks on exFAT

`scripts/build_pack.py` assembles the pack by **hardlinking** each download into the
pack (`place()` in `scripts/build_pack.py`), so a build costs almost no extra disk.
It builds into a hidden staging directory next to OUT_DIR and renames it into place
on success, so the staging area is on the same filesystem as OUT_DIR and everything
below applies to it just the same. When a hardlink fails it falls back to copying —
with no message. On exFAT (and whenever downloads and output are on different
devices) `os.link` always fails, so every failure below is silent until it costs
hours, fills a disk, or surfaces as a refusal from the signing/torrent validators.

- **Hardlinks do not exist.** The ~32 GB pack is copied in full instead of linked,
  which needs either 32 GB free on the external disk or a second full copy on the
  internal disk that hardlinks were meant to avoid, and takes the USB transfer time
  on top of the build.
- **File modes are lost.** exFAT has no POSIX permissions, so `chmod` calls in
  `build_pack.py` (launchers and `.command` files to `755`, reader binaries in
  unpacked archives according to their tar modes, spec `mode` fields) silently do
  nothing useful. A pack built or copied on exFAT can have launchers and reader
  binaries (for example the library server) without the executable bit; they will
  not run by double-clicking, only via the `sh Start-Library.sh` route.
- **macOS sidecar files (`._*`, `.DS_Store`).** macOS stores extended attributes on
  exFAT/FAT volumes as AppleDouble `._<name>` files next to each file, and Finder
  adds `.DS_Store`. Where they appear matters:
  - Present **while `build_pack.py` writes `MANIFEST.tsv`** (for example OUT_DIR's
    parent is on the external disk, so the hidden staging directory is too): its
    manifest walk lists every regular file it finds, dotfiles included, so
    sidecars get hashed into `MANIFEST.tsv`.
    `sign_manifest.sh` and `make_torrent.py` then skip dotfiles when walking the
    disk, so signing refuses with "missing file listed in MANIFEST.tsv" — after
    the whole build and hash.
  - Created **later** (copying a finished pack onto the disk, browsing it in
    Finder): both validators and torrent creation skip dotfiles, so nothing
    refuses, but the archive copy carries junk files that are in neither the
    manifest nor the torrent. Delete them after every copy and after browsing
    (procedure below).
- **Case-insensitive names.** exFAT is case-insensitive (case-preserving), and so
  is a default macOS APFS volume. Two output paths differing only by case would
  collide: the second write overwrites the first during the build, completeness
  checks still "find" both paths, and the manifest only ever contains one of
  them — so the case-collision checks in `sign_manifest.sh`/`make_torrent.py`
  cannot catch it. The pack's paths must have no case-only collisions; the
  preflight check warns when a filesystem is case-insensitive.
- **Names exFAT cannot hold.** exFAT follows the Windows name rules: no
  `"` `*` `:` `<` `>` `?` `\` `|` and no trailing dots or spaces. A downloaded
  file with such a name cannot be copied or built there at all.
- **Symlinks do not exist.** Anything stored on exFAT loses its symlinks: they
  become copies or break. The pack itself already converts symlinks inside
  reader archives into real copies for exactly this reason (USB sticks and
  Windows handle them badly). If downloads are recreated from an archive copy
  held on exFAT, expect former symlinks (for example map fonts) to arrive as
  real files — larger, but usable.
- **No journal, slow re-hashing.** exFAT is not journaled; unplugging or losing
  power mid-write can corrupt the volume. Building there also means several full
  reads of ~32 GB over USB — the build's manifest hash, then the manifest check
  and piece hashing in `make_torrent.py` — each able to expose a sleeping or
  dropped disk halfway through.
- **Symlinked output paths hide all of the above.** If the output folder, or any
  parent folder, is a symlink to the external disk (for example a `release/`
  folder replaced by a link to `/Volumes/<DISK>/...`), the build writes to exFAT
  while every path in the log looks like a normal internal `release/...` path,
  and the build only works while the disk is plugged in. A symlink *as* the
  output folder itself is refused by `build_pack.py` (it treats even a dangling
  symlink as an existing path) and by the preflight check. Never build through a
  symlink, and never into a folder that could resolve into an already-released
  pack: signing through such a link would overwrite the released pack's
  signature (see DESKTOP-RELEASE.md).

What the validators do catch, but only late: `sign_manifest.sh` and
`make_torrent.py` refuse unlisted non-hidden files, missing or changed files
(size/SHA-256 against `MANIFEST.tsv`), case-colliding manifest rows, and
symlinks inside the pack. None of them can restore executable bits, undo a
fallback copy, or detect a case-collision overwrite that happened during the
build. That is what the preflight check is for.

## Preflight: check the filesystem before building

```sh
python3 -I scripts/check_build_fs.py release/downloads release/Estudely-Ark-vX.Y-YYYY-MM
```

Run this before fetching and again before building, with the real downloads and
output paths. It creates small probe files in both locations (and removes them
afterwards), and checks:

- hardlinks work **within** each directory and **from downloads into the output
  folder's parent** (where `build_pack.py` stages the pack; same
  device/filesystem) — the exact operation it silently falls back from;
- the executable bit survives a `chmod`;
- downloads and output are on the same device;
- where each symlinked path really lives, whether the output folder itself is a
  symlink or already exists, and whether either path resolves onto an external
  volume (`/Volumes/<DISK>` on macOS);
- the filesystem type where the operating system reports one (exFAT/FAT is
  refused), and case-sensitivity (a warning only: a default internal APFS volume
  is case-insensitive too).

It exits non-zero with `REFUSED:` lines for a release build on an unsafe
filesystem. Fix the location rather than overriding: move downloads and output
to the internal disk on one filesystem. `--allow-copy-fallback` downgrades
refusals to warnings for small non-release test builds only — a release pack
built that way would carry the full-copy cost and lost executable bits.

If the downloads folder does not exist yet, the nearest existing parent is
probed (that is the filesystem `fetch_release.sh` will create it on); run the
check again after fetching if the layout changed.

## Safe procedure: build on the internal disk

1. Put the repository, `release/downloads` and the new output folder on the
   internal disk, all on the same filesystem, with room for the downloads
   (~32 GB) plus the comparatively small extra the unpacked/generated files add
   on top of the hardlinked payload.
2. Run the preflight check above and read the resolved (real) paths it prints:
   neither may point at an external volume or through a symlink to one, and the
   output folder must not exist yet.
3. Fetch, generate the strict spec and build into a brand-new versioned folder,
   following DESKTOP-RELEASE.md steps 1–3. Confirm the build prints
   `completeness:` with `0 skipped`; with hardlinks working, the build should
   not consume a second copy of the downloads.
4. Verify, sign, reserve/verify the Internet Archive item and create the
   torrent on the internal copy (DESKTOP-RELEASE.md steps 4–7).
5. Only now is the pack finished: a byte-for-byte archive copy of it may go to
   the external disk, as below.

## Safe procedure: archive a finished pack on exFAT

For cold storage of a signed, verified pack (and for loose extra files kept
alongside it). The archive copy is storage, not a workspace: never sign, build
or re-create the torrent from it, and expect executable bits to be absent
there — launch it with `sh Start-Library.sh` if it is ever run from the disk.

1. Copy the finished internal pack to the external disk, for example:
   ```sh
   COPYFILE_DISABLE=1 cp -R release/Estudely-Ark-vX.Y-YYYY-MM /Volumes/<DISK>/Estudely-Ark/
   ```
   `COPYFILE_DISABLE=1` stops macOS `cp` from writing AppleDouble sidecars;
   other copy tools may still create them, hence step 2 regardless of tool.
2. Remove any sidecars from the copy (and repeat after any later Finder browse):
   ```sh
   find /Volumes/<DISK>/Estudely-Ark/Estudely-Ark-vX.Y-YYYY-MM \( -name '._*' -o -name '.DS_Store' \) -delete
   ```
3. Verify the archive copy file by file against its signed manifest — this
   reads ~32 GB over USB, so keep the disk powered and connected throughout:
   ```sh
   sh /Volumes/<DISK>/Estudely-Ark/Estudely-Ark-vX.Y-YYYY-MM/Verify.sh
   ```
   It must report the copy genuine and undamaged. (Verify checks the files
   listed in the manifest, which is why step 2 is still needed for cleanliness.)
4. Eject the disk properly before unplugging it.

## If the only copy is already on the external disk

- Verify it first (`sh .../Verify.sh` as above) and delete any `._*`/`.DS_Store`
  sidecars.
- Do not build in place and do not point a new output folder through a symlink
  to it. Recreate downloads on the internal disk — from the verified archive
  pack plus any extra files kept with it, or with a fresh fetch
  (`scripts/fetch_release.sh`, ~32 GB) — then build a new versioned folder
  internally per the procedure above.

## Symptoms

| Symptom | Likely cause |
| --- | --- |
| Build takes hours and needs ~32 GB extra | Hardlink fallback: output on exFAT, or downloads and output on different devices. Run the preflight check. |
| Signing refuses: "missing file listed in MANIFEST.tsv: ._*…" | Sidecar files were swept into the manifest during the build. Rebuild internally; delete sidecars from any archive copy. |
| Launchers/readers will not run from the copy, `sh` route works | Executable bits lost on exFAT. Rebuild or restore the working copy internally. |
| Paths look internal but the build only works with the disk plugged in | Output parent is a symlink to the external disk. Use a real internal folder. |
| `already exists` from `build_pack.py` for a new output folder | The output path is a (possibly dangling) symlink or a leftover directory. Choose a real, non-existent path. |
