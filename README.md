# Estudely Ark

A free, offline collection of useful knowledge for India: encyclopedia, health books, water and food guides, repair manuals, full India maps, school science, programming manuals, and an optional local AI. It's spread by BitTorrent, USB and local Wi-Fi, and keeps working with no internet. Get it at https://ark.esdy.cc: the desktop pack by torrent, or the Android app.

This repository holds the build tooling for the desktop pack and the Android app's source, not the content (about 32 GB, downloaded from upstream sources).

- What we're building and why: [docs/SCOPE.md](docs/SCOPE.md)
- Test results so far: [docs/PROTOTYPE-RESULTS.md](docs/PROTOTYPE-RESULTS.md)
- Candidate content with exact sizes and checksums: [manifest/candidates.tsv](manifest/candidates.tsv)
  See the [manifest guide](manifest/README.md) for how to interpret the `version` column.
  See the [candidate size evidence](research/candidate_size_evidence.tsv) for dated metadata checks
  keyed by manifest ID. A `match` confirms the recorded byte count from the listed source.

## Build

> **Warning:** Never run `build_pack.py`, `sign_manifest.sh`, or `make_torrent.py` against an already-released pack folder or a symlink pointing to one — `sign_manifest.sh` would overwrite `MANIFEST.tsv.sig` and `KEYS/allowed_signers` in the released pack. Always follow [docs/publishing/DESKTOP-RELEASE.md](docs/publishing/DESKTOP-RELEASE.md) with a fresh downloads directory and a new versioned output folder, on an internal hardlink-capable filesystem for both — never build onto an external exFAT disk or through a symlink to one (see [docs/publishing/EXFAT-EXTERNAL-DISK.md](docs/publishing/EXFAT-EXTERNAL-DISK.md)).

```sh
scripts/fetch_release.sh                                        # about 32 GB into release/downloads (resumable)
python3 -I scripts/make_release_spec.py --strict release/downloads src/release-spec.json "vX.Y, Month YYYY"
python3 -I scripts/build_pack.py --strict src/release-spec.json release/downloads release/Estudely-Ark-vX.Y-YYYY-MM
scripts/sign_manifest.sh KEY release/Estudely-Ark-vX.Y-YYYY-MM                # release key: maintainer only
uv venv --python 3.13 tools/lt-venv
uv pip install --python tools/lt-venv/bin/python --require-hashes -r scripts/requirements-torrent.txt
tools/lt-venv/bin/python scripts/make_torrent.py release/Estudely-Ark-vX.Y-YYYY-MM release/Estudely-Ark-vX.Y-YYYY-MM.torrent \
  --from-meta release/Estudely-Ark-v1.0-2026-11.torrent.json --creation-date "$(date +%s)" \
  --web-seed https://archive.org/download/estudely-ark-vX.Y-YYYY-MM/
scripts/sync_torrent.sh release/Estudely-Ark-vX.Y-YYYY-MM.torrent.json   # copy + verify every torrent copy and the site magnet
```

### Continuous integration

- [Pack test](.github/workflows/pack-test.yml) builds a partial pack, checks the launchers on Windows and Linux x64, and makes a test torrent on Linux. Both runners verify a shared download cache. Windows ARM64 and AI are opt-in on manual runs. To inspect the inputs offline, run `scripts/ci/fetch_ci_subset.sh dl --no-ai --dry-run` with Python 3.13.
- [Android test](.github/workflows/android-test.yml) runs unit tests and lint, compiles the device tests and builds unsigned release APKs with NDK `28.2.13676358`. [Device checks](android/README.md) run separately.

Both workflows run in full on relevant pull requests, direct pushes to `main` and manual dispatches. On a merge, each workflow checks its own latest PR run for that head commit. It reuses a success only when the PR merged at the pushed commit and the tested merge tree matches the pushed tree, including for squash merges. Missing or inconclusive evidence triggers a full run. Use **Run workflow** to force a fresh build.

## Android app

Download: [Google Play](https://play.google.com/store/apps/details?id=cc.esdy.ark) or the [latest GitHub release](https://github.com/amanverasia/estudely-ark/releases/latest). An F-Droid listing is planned for early 2027. Android 8.0 or newer. Signing certificate SHA-256 `9cf9432f4270f8c3a54c677b349b319ea2981d93fb227e1f483fa47de680447d`.

The app (`cc.esdy.ark`, source in `android/`, Java with libzim, libtorrent4j and BouncyCastle) checks files from the v1 torrent against the signed manifest with the release key built into the app. It reads ZIM archives, PDFs and the India map offline. Downloads wait for Wi-Fi unless the user allows mobile data. Optional background seeding requires charging and an unmetered network.

[Android 3.1.1](docs/publishing/release-notes-v3.1.1.md) opens on Quick Find. Search saved book and PDF titles alongside articles, or use the built-in catalogue before your first download. Switch to [Ask Ark](docs/ASK-ARK.md) for passages with citations. Ark saves up to four recent searches on your phone and keeps questions out of that list.

Open **Tools** to check your library, use the map, study, [share a local reading room](docs/PHONE-TO-PHONE.md), find bookmarks and notes, import books or back up reading data. You can also [reuse files from a drive](docs/EDITION-UPGRADES.md). [Mesh research](docs/MESH-LAB.md) runs separately as a simulation.

Build (a Linux machine with JDK 21, Android SDK 36, Build Tools 36.0.0 and NDK r28c; copy `scripts/local.env.example` to `scripts/local.env` first):

```sh
scripts/android_sync.sh assembleDebug                    # debug build, app ID cc.esdy.ark.debug
scripts/android_sync.sh testDebugUnitTest                 # unit tests
scripts/android_sync.sh assembleRelease bundleRelease     # unsigned per-ABI + universal APKs, and the Play bundle
scripts/sign_apk.sh                                       # maintainer only: signs with the release key
```

F-Droid's build of 2.0 reproduced our APKs. For 3.1.1, applying the release signatures to our unsigned builds reproduced all four signed APKs byte for byte. Store text and screenshots: `fastlane/metadata/android/en-US/`. Release steps: [docs/publishing/CHECKLIST.md](docs/publishing/CHECKLIST.md). Test results: [docs/PROTOTYPE-RESULTS.md](docs/PROTOTYPE-RESULTS.md). Privacy policy: https://ark.esdy.cc/privacy

## Status

- Desktop pack v1.0: released 16 November 2026.
- Android app: 2.0 and 2.0.1 (bookshelf redesign) released 17 November 2026; 2.1 (SD-card storage, phone-friendly DevDocs, themes, About) on 18 November 2026; 2.1.1 (PDF zoom and remembered page, archive titles) the same day; 2.1.2 (search fixes) on 18 November 2026; 2.1.3 (full-text search fix, background search, PDF cache cleanup) on 8 December 2026; 2.2 (library-wide search, continue reading, import from USB or SD card, phone-to-phone sharing) and 2.2.1 (USB/SD wrapper-folder import and offline-sharing fixes) the same day; 2.3 (pause and resume each subject on its own, live connection details) and 2.3.1 (phone-to-phone sharing shows the right Wi-Fi address) on 9 December 2026.
- [Android 2.4](docs/publishing/release-notes-v2.4.md) on 15 December 2026: Hindi interface, PDF page jumps, chapter links and selectable text, download controls and fixes for long transfers.
- [Android 3.0](docs/publishing/release-notes-v3.0.md): signed and [tested directly over 2.4](docs/PROTOTYPE-RESULTS.md#android-30-signed-release-checks-15-dec-2026) on 15 December 2026.
- [Android 3.1](docs/publishing/release-notes-v3.1.md) (Quick Find and the Tools drawer): signed and [tested over 3.0](docs/PROTOTYPE-RESULTS.md#android-31-signed-release-checks-16-dec-2026) on 16 December 2026. Install the update over your existing copy to keep your library and reading data.
- [Android 3.1.1](docs/publishing/release-notes-v3.1.1.md): smaller installers, independent book checks, interrupted import and backup recovery, and fixes for readers, search and downloads. Signed and [tested over 3.1](docs/PROTOTYPE-RESULTS.md#android-311-signed-release-checks-16-dec-2026) on 16 December 2026.
- Bugs and questions: [GitHub issues](https://github.com/amanverasia/estudely-ark/issues).

## Licence

Code in this repository: GNU General Public License v3.0 or later ([LICENSE](LICENSE)); the Android app uses the libzim bindings from the libkiwix Android package (GPL-3.0). Copyright 2026 Aman Verasia.

The pack's content is not in this repository and keeps its own licences (Wikipedia CC BY-SA, Hesperian, PhET and iFixit non-commercial, OpenStreetMap ODbL, and others), listed in the pack's credits. The pack and the app are free and stay free.
