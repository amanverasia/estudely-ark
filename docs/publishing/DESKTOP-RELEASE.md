# Desktop pack release checklist

> **Warning — never build, sign, or generate a torrent against an already-released pack folder or a symlink to one.**
> Running `scripts/sign_manifest.sh` on a released directory overwrites `MANIFEST.tsv.sig` and `KEYS/allowed_signers` inside the pack, breaking the published fingerprint and torrent. Always build into a brand-new versioned output directory and keep a fresh downloads folder.

## 1. Prepare a fresh workspace
- Use a local filesystem that supports hardlinks (APFS, ext4, NTFS) for `release/downloads` and the build output so `build_pack.py` does not duplicate ~32 GB. Both must be on the same filesystem — hardlinks cannot cross devices.
- Never assemble, sign or create the torrent on an external exFAT disk, or through a symlink to one: hardlinks fail (silently, to a full ~32 GB copy), file modes/executable bits are lost, and macOS `._*` AppleDouble/`.DS_Store` sidecars can be swept into `MANIFEST.tsv` and break signing. Run `scripts/check_build_fs.py` before building (step 3), and follow [EXFAT-EXTERNAL-DISK.md](EXFAT-EXTERNAL-DISK.md) for what breaks and the safe way to archive a finished pack onto an external disk.
- Keep the downloads folder clean (`release/downloads` should be empty or hold only verified downloads from `fetch_release.sh`).

## 2. Fetch upstream content
Run `scripts/fetch_release.sh --dry-run` to check the download plan, maps and
recorded sizes offline. Kiwix mirror resolution during a real fetch uses up
to six simultaneous HEAD requests, with a 20-second limit per URL. Remove
`release/aria2-input.txt.mirrors.json` to refresh the six-hour mirror cache.
Only prototype paths selected by the plan are reused. Hesperian size checks
use the ETag estimates in `research/hesperian_sizes.tsv`, which the tests
compare with the measured sizes of the 432 PDFs in the shipped v1 manifest.

```sh
scripts/fetch_release.sh    # about 32 GB into release/downloads (resumable)
```
Confirm `fetch_release.sh` exits 0 (`aria2c` and map/GeoNames downloads all complete).

The desktop map is extracted from a dated Protomaps planet build using the pinned
pmtiles CLI. On a fresh downloads directory the script selects the newest dated
build by default. Set `PROTOMAPS_URL=https://build.protomaps.com/YYYYMMDD.pmtiles`
to choose a specific build. The script verifies the CLI archive and executable
on macOS and Linux. An optional local binary set with `PMTILES` must match the
same pinned executable hash for the build machine.

Keep `release/downloads/map-release-record.json` with the release outputs and
include its contents in the release notes. The record contains the CLI release
and executable SHA-256, the exact planet URL, extraction bounds and maximum zoom,
and the byte size and SHA-256 of the extracted map. It also contains the GeoNames
download URLs and UTC date, and the byte sizes and SHA-256 values of the downloaded
dumps, unpacked `IN.txt` and generated `places.tsv`. Keep the downloaded GeoNames
files with the record, since the upstream dump URLs serve changing data. Reruns
reuse the recorded planet extract and snapshot when their files match the record.
Use a fresh downloads directory to select a new planet build and GeoNames snapshot
together.

## 3. Generate strict spec and assemble a new pack
Pick a new versioned output path (for example `release/Estudely-Ark-vX.Y-YYYY-MM`) that does not exist and is not a symlink to a released pack. Confirm downloads and output are on the same internal hardlink-capable filesystem (never an external exFAT disk or a path through a symlink to one — see [EXFAT-EXTERNAL-DISK.md](EXFAT-EXTERNAL-DISK.md)):
```sh
python3 -I scripts/check_build_fs.py release/downloads release/Estudely-Ark-vX.Y-YYYY-MM
python3 -I scripts/make_release_spec.py --strict release/downloads src/release-spec.json "vX.Y, Month YYYY"
python3 -I scripts/build_pack.py --strict src/release-spec.json release/downloads release/Estudely-Ark-vX.Y-YYYY-MM
```
Confirm the `completeness:` line prints all modules present, all catalogue entries matched, and `0 skipped` before `MANIFEST.tsv` is written. The build stages into a hidden directory next to the output and renames it into place only on success, so a failed build leaves no partial pack to remove before retrying.

Both generators and `build_pack.py` accept `--dry-run`. The builder checks
destinations and required inputs without extracting archives, hashing or creating
the output. `sign_manifest.sh --dry-run` validates the public key, manifest and
sizes without signing. `make_torrent.py --dry-run` checks its normal release
inputs, including the manifest hashes, without writing a torrent or metadata.

## 4. Verify locally before signing
- Run `sh Verify.sh` (and test with a throwaway key if verifying `sign_manifest.sh` flow on a temporary copy).
- Compare the byte sizes and SHA-256 values for `Desktop-Map/india.pmtiles` and
  `Desktop-Map/places.tsv` in the pack's `MANIFEST.tsv` with the map release record.
- Smoke-test `Start-Library.sh`, `Start-AI.sh` (if hardware allows), and the desktop map viewer offline.

## 5. Sign `MANIFEST.tsv` (maintainer only)
Keep the Ed25519 signing key outside both the repository and the pack folder:
```sh
scripts/sign_manifest.sh /path/to/release-key release/Estudely-Ark-vX.Y-YYYY-MM
```
Confirm the printed key fingerprint matches the published release key (`SHA256:PAm9fPRpBLPaPXZVXO3g+ixxl4QW/LSjIhvWDe7uZ4E`). Never re-run this against an already-published pack.

## 6. Reserve the Internet Archive identifier, upload, and verify (maintainer, after approval)
The web-seed URL is baked into the torrent, so the identifier must be claimed and the upload verified **before** the torrent is created or published: if the upload is rejected or the item later goes dark, a published torrent would point at nothing. Do not upload anything before the maintainer approves the exact title/description and destination.

Set up the pinned Internet Archive tools from the repository root. For a first-time setup, run `tools/ia-venv/bin/ia configure` to configure the S3 credentials.

```sh
uv venv --python 3.13 tools/ia-venv
uv pip install --python tools/ia-venv/bin/python --require-hashes -r scripts/requirements-ia.txt
```

Write the approved item description to a text file outside the pack (for example `release/ia-description-vX.Y.txt`), then reserve the identifier. `--reserve-only` validates the identifier and claims it by uploading the pack's smallest file with the item metadata (the first upload creates the item); it refuses if the identifier is already in use for other files or is dark.
```sh
tools/ia-venv/bin/python -I scripts/ia_upload.py \
  release/Estudely-Ark-vX.Y-YYYY-MM estudely-ark-vX.Y-YYYY-MM \
  --title "Estudely Ark vX.Y (Month YYYY): free offline knowledge for India" \
  --description-file release/ia-description-vX.Y.txt \
  --reserve-only
```
Then upload the full pack (resumable; the reserve file is skipped). The upload polls until the Archive lists every file with matching size and MD5 and the item is live, or `--verify-timeout` expires.
```sh
tools/ia-venv/bin/python -I scripts/ia_upload.py \
  release/Estudely-Ark-vX.Y-YYYY-MM estudely-ark-vX.Y-YYYY-MM \
  --title "Estudely Ark vX.Y (Month YYYY): free offline knowledge for India" \
  --description-file release/ia-description-vX.Y.txt \
  --done-log release/ia-upload-vX.Y.log
```
(Keep the full output in the done-log: `ia_upload.py` prints one progress line per accepted file, and a later resumed run should be given `--done-log` pointing at it so accepted files count as done before the Archive lists them.)

Confirm with `--verify-only` (re-run it until it passes if the Archive is still processing; add `--metadata-json` with a saved `https://archive.org/metadata/<identifier>` response to check a snapshot offline):
```sh
tools/ia-venv/bin/python -I scripts/ia_upload.py \
  release/Estudely-Ark-vX.Y-YYYY-MM estudely-ark-vX.Y-YYYY-MM \
  --title "Estudely Ark vX.Y (Month YYYY): free offline knowledge for India" \
  --verify-only
```
It must report the item live (not dark) and complete (every pack file listed with matching size and MD5). Do not create or publish the torrent until it passes; if the item goes dark later, restore it or re-verify before announcing.

## 7. Create the torrent deterministically and commit metadata
Set up the pinned libtorrent environment from the repository root. The local test peer (`scripts/lt_peer.py`) uses the same environment.

```sh
uv venv --python 3.13 tools/lt-venv
uv pip install --python tools/lt-venv/bin/python --require-hashes -r scripts/requirements-torrent.txt
```

Pass explicit trackers, BEP 19 web seed (trailing `/` matching the reserved identifier), comment, `--creation-date`, `--release-key`, `--ia-identifier`, and `--ia-verified` (only after step 6's verification passed; `make_torrent.py` refuses an archive.org web seed without them). `--from-meta` may supply `--ia-identifier`, but `--ia-verified` must be passed explicitly for each new pack.
```sh
tools/lt-venv/bin/python scripts/make_torrent.py \
  release/Estudely-Ark-vX.Y-YYYY-MM \
  release/Estudely-Ark-vX.Y-YYYY-MM.torrent \
  --release-key SHA256:PAm9fPRpBLPaPXZVXO3g+ixxl4QW/LSjIhvWDe7uZ4E \
  --creation-date "$(date +%s)" \
  --tracker udp://tracker.opentrackr.org:1337/announce \
  --tracker udp://open.demonii.com:1337/announce \
  --tracker udp://tracker.torrent.eu.org:451/announce \
  --tracker udp://open.stealth.si:80/announce \
  --tracker udp://exodus.desync.com:6969/announce \
  --web-seed https://archive.org/download/estudely-ark-vX.Y-YYYY-MM/ \
  --ia-identifier estudely-ark-vX.Y-YYYY-MM \
  --ia-verified \
  --comment "Estudely Ark vX.Y (Month YYYY). Free offline knowledge for India. Check your copy with Verify; release key SHA256:PAm9fPRpBLPaPXZVXO3g+ixxl4QW/LSjIhvWDe7uZ4E"
```
Commit the generated `release/Estudely-Ark-vX.Y-YYYY-MM.torrent.json` so the exact torrent parameters remain reproducible in git.

## 8. Distribute and seed
- Re-run the step 6 `--verify-only` check immediately before announcing, so a newly dark item is caught while the torrent is still unpublished.
- Sync every copy of the torrent and the site magnet from that metadata, and verify them:
  ```sh
  scripts/sync_torrent.sh release/Estudely-Ark-vX.Y-YYYY-MM.torrent.json
  scripts/sync_torrent.sh --check release/Estudely-Ark-vX.Y-YYYY-MM.torrent.json
  ```
  This copies the `.torrent` to `release/`, `android/app/src/main/assets/` and `site/public/`, regenerates the magnet link, torrent-file size, SHA-256 and both info hashes in `site/public/index.html`, and checks the copies and displayed signing fingerprint against the `.torrent.json`. Commit the Android asset, site torrent and `index.html` changes it makes.
- Set the release to seed in `scripts/seed.env` (torrent name, port; commit it): that file is the seeder's configuration source of truth. The seeder's machine-specific settings (host, data directory, interface) stay in `scripts/local.env` (see `scripts/local.env.example`).
- On a fresh seeder, copy `scripts/requirements-torrent.txt` into the seeder directory and create the environment that `start.sh` uses:
  ```sh
  uv venv --python 3.13 venv
  uv pip install --python venv/bin/python --require-hashes -r requirements-torrent.txt
  ```
- Deploy the pack and the seeder scripts to the always-on seeder from this repo (never hand-edit the copies on the seeder):
  ```sh
  scripts/seed_check.sh    # compares the deployed copies with this repo; exit 0 = in sync, 1 = drift (it prints what differs)
  scripts/seed_deploy.sh   # copies seed.py, seed_start.sh (as start.sh), seed.env, seed-local.env and the torrent; does not restart the seeder
  ```
  Then restart the seeder on the seeder host (stop the old process and start `start.sh` there), confirm it passes a full piece check, and run `scripts/seed_check.sh` again (expect: in sync).
