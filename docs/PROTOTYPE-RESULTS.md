# Phase B prototype: results

Initial prototype tested 16 November 2026. Later sections record subsequent releases and test dates. Prototype pack: `prototype/Offline-Pack-proto` (6.63 GB, 1,162 files, not for distribution).
Built with `scripts/build_pack.py src/proto-spec.json prototype/downloads prototype/Offline-Pack-proto`.

"Offline" on macOS means the servers ran under `sandbox-exec` with `scripts/offline.sb`, which blocks every network connection except to this machine. Any hidden download would have failed. On the VM, servers were bound to 127.0.0.1 but not network-isolated.

## What was tested

| # | Test | macOS 15+ Apple Silicon (M1, 8 GB) | Linux ARM64 (Ubuntu 24.04, Neoverse-N1, VM) |
|---|---|---|---|
| 1 | All downloads match upstream checksums (SHA-256 for Kiwix ZIMs, models and Organic Maps APK; MD5 for Kiwix releases) | PASS | PASS |
| 2 | `Start-Library` starts kiwix-serve + miniserve with no internet | PASS (sandboxed) | PASS (localhost) |
| 3 | `START-HERE.html` catalogue, search, links; zero external resources | PASS (browser resource list empty of non-local URLs) | PASS (HTTP probes) |
| 4 | ZIM content opens via undated alias URLs (`/content/zimgit-water_en/`) | PASS | PASS |
| 5 | Full-text search inside a ZIM | PASS | PASS |
| 6 | Hesperian PDFs served | PASS | PASS |
| 7 | Desktop map: Delhi renders with tiles, fonts (incl. Devanagari) and icons, all local | PASS after fix (see bugs) | HTTP probes only, no browser |
| 8 | E4B text chat via `Start-AI`, offline | PASS | PASS |
| 9 | E4B image input (identified New Delhi, India Gate, Rashtrapati Bhavan from a map screenshot) | PASS, slow | IMPRACTICAL: >10 min on 2 CPU threads; stopped to protect production |
| 10 | Sign manifest, verify, detect a changed byte, detect an edited manifest | PASS | not run |
| 11 | Torrent: select one module only (Health) in Transmission from an aria2 full seed | PASS (files match manifest) | not run |
| 12 | Torrent: forced recheck | PASS (23.07 MB verified) | not run |
| 13 | Torrent: a partial peer (Health only) uploads that module to a third client with no full seed online | PASS | not run |
| 14 | Torrent: resume after a hard crash (kill -9) | INCONCLUSIVE: aria2 restarted from 0% because it saves state every 60 s; Transmission's result was ambiguous | not run |
| 15 | Android: Organic Maps loads pre-downloaded India files offline | NOT TESTED (needs a phone) | |
| 16 | macOS Gatekeeper on a pack downloaded via a browser/torrent app | NOT TESTED (needs a clean Mac) | |
| 17 | Windows, Intel Mac, Linux x64 | NOT TESTED | |

## AI measurements (Gemma 4 E4B QAT Q4_0 + image/audio projector, 8,192 context)

| Machine | Load time | Prompt speed | Generation speed | Memory |
|---|---|---|---|---|
| M1, 8 GB, ordinary desktop apps open | about 20-24 s | 7-30 tokens/s | 8.3 tokens/s first run; 1.7-4 tokens/s once memory was tight (about 3 GB of swap in use) | Free memory fell from 42% to 10% during the first answer |
| Neoverse-N1 VM, 2 of 4 threads, lowest priority | about 14 s | 16.4 tokens/s | 4.8 tokens/s | About 4 GB extra used; RSS 9.1 GB including the memory-mapped model file |

The VM figures were measured with only 2 threads, so a dedicated 4-core ARM machine should be faster. That hasn't been measured. 12B was not tested anywhere: the Mac has too little RAM and the VM too little free disk.

## Bugs found and fixed

1. **Map fonts failed to load.** `new URL()` percent-encoded the `{fontstack}`/`{range}` placeholders. Fixed in `src/mapviewer/index.html`.
2. **Gemma 4 thinks before every answer by default.** About 1,700 characters of hidden reasoning per question, roughly doubling wait time, and with a token limit set it can use the whole budget before answering. `Start-AI.sh` now passes `--reasoning off`; `AI_THINK=on` turns it back on.
3. **Start-AI passed the image/audio file even when absent.** Fixed.
4. **Verify printed no key fingerprint.** Wrong `awk` column. Fixed.

## Findings that change the plan

1. **Use piece-aligned (hybrid v1+v2, BEP 47 pad files) torrents.** With a plain v1 torrent, choosing only Health also created 13 neighbouring files from other modules (small llama.cpp binaries, partial `.mwm` and `.part` files). Worse, `Verify.sh` then correctly reports those partial files as "damaged", which would alarm users. `transmission-create` only makes v1 torrents, so the release needs a libtorrent-based creator. Decision needed in Phase C: tool choice, and checking that target clients handle hybrid torrents.
2. **macOS binaries are unsigned (ad-hoc).** `spctl` rejects llama-server and kiwix-serve, so Gatekeeper will block them if quarantined. The launchers clear quarantine on our own folders, but the `.command` launcher itself may be blocked first. Must be tested on a clean Mac with a browser- or torrent-app download, and the instructions written from what actually happens.
3. **Transmission refuses peer connections when it finds no route to the internet.** It logged "no network connections possible" inside the sandbox. A real Wi-Fi network without internet still has a router route, so this is probably a sandbox artefact. Test LAN-only sharing on a real offline network before promising it.
4. **Image input is a fast-machine feature.** It's fine on Apple Silicon and impractical on modest CPUs. Describe it that way.
5. **8 GB machines are borderline for E4B** with other apps open. Advise closing other apps; publish measured speeds, not minimums.
6. **Kiwix release checksums are MD5**, so they only detect download corruption. Our own signed SHA-256 manifest provides the real authenticity check.
7. **Undated ZIM aliases work**, so catalogue links won't break when an archive is updated to a newer edition.
8. **miniserve (2-6 MB per platform) works** as the static/range server for the map viewer. Desktop maps need the library server running; the page explains this if opened as a plain file.

## Phase C follow-up (16 November 2026): piece-aligned torrent

Tool: `scripts/make_torrent.py` (libtorrent 2.1.1 in `tools/lt-venv`), hybrid v1+v2 with BEP 47 pad files. Test peers: `scripts/lt_peer.py` (libtorrent) and Transmission 4.1.4, all on 127.0.0.1.

| # | Test | Result |
|---|---|---|
| 18 | libtorrent client, Health only, from a libtorrent seed | PASS: 4 files, **0 files from other modules** (the v1 torrent leaked 13) |
| 19 | Transmission 4.1.4 opens a libtorrent hybrid torrent | **FAIL as made**: "duplicate path .pad/1025936". libtorrent names pads by size, so equal-size pads collide. Fixed by giving each pad a unique name (`.pad/<index>`); hashes unchanged |
| 20 | Transmission, Health only, after the fix | PASS: 4 Health files, all match the manifest; no partial files from other modules |
| 21 | Transmission and pad files | Transmission doesn't honour BEP 47: it downloads and **stores** the zero-filled pads in a `.pad` folder. README tells users it is safe to delete |

Padding cost depends on piece size and the number of small files. The prototype had 934 files under 64 KB (map fonts), giving 2.4 GB of nominal padding at 2 MiB pieces. Fix: `scripts/pack_fonts.py` packs the 1,024 glyph files into one `glyphs.bin` that the map page reads with HTTP Range requests. Tested offline with the full India z14 map: Delhi street level renders with Latin and Devanagari labels; zero non-local requests.

Other notes:
- `transmission-daemon` crashes on macOS when it forks into the background (Objective-C fork-safety abort). Run it with `-f` for tests.
- download.kiwix.org sends aria2 a Metalink file instead of the data (aria2 advertises Metalink in Accept). `make_release_urls.py` resolves Kiwix URLs to a mirror first; the SHA-256 check caught the bad files.

## Full v1 test build (16 November 2026)

`release/Offline-Pack`: 1,094 files, 30,785,360,460 bytes (30.79 GB), built from `src/release-spec.json` (generated by `scripts/make_release_spec.py`). Hardlinked from `release/downloads`, so it costs under 1 GB of extra disk. Signed with a throwaway key only.

Downloads: all checked. SHA-256 where upstream publishes it (ZIMs, models, miniserve, Organic Maps APK); Kiwix MD5 for Kiwix programs; upstream sizes for Organic Maps regions. Problems found and handled:
- Kiwix Android APK 3.14.1: Kiwix's `.md5` file doesn't match the APK served by both the main server and the dotsrc mirror (both serve identical bytes). Probably a stale checksum after re-signing. Accepted; Android checks the APK signature on install.
- Two Hesperian chapters (`en_hcwd_2026_06/07.pdf`) arrived truncated through aria2 (the server sends no Content-Length). Caught by comparing with the ETag size estimates; re-fetched with curl. All 432 PDFs now end in `%%EOF`.
- Two Hesperian back-matter PDFs (`en_hcwd_2026_bm.pdf`, `en_midw_2026_bm.pdf`) are 404 upstream. Left out.

| # | Test (macOS, M1, sandboxed with no network) | Result |
|---|---|---|
| 22 | `sh Start-Library.sh` serves all 31 ZIMs | PASS |
| 23 | All 50 catalogue links in START-HERE resolve | PASS |
| 24 | Full-text search (Wikipedia Medicine, "malaria": 1,871 results) | PASS |
| 25 | Desktop map, full India z14: Delhi and Kochi at street level; zero non-local requests | PASS. One icon ("townhall") missing from the sprite set |
| 26 | Verify on the full pack | PASS: 1,094 OK, about 28 s |
| 27 | Release torrent: 512 KiB pieces, 59,394 pieces, 3.3 MB `.torrent`, 0.35 GB nominal padding | Made |
| 28 | Transmission 4.1.4 downloads top-level files + Health only from a libtorrent seed (2.22 GB) | PASS: 449 files, nothing from other modules, Verify GOOD. 115 MB of `.pad` files stored |
| 29 | Executable bits after a Transmission download | **FAIL**: Transmission ignores the torrent's executable flag, so `.command`/`.sh` can't be double-clicked. README now gives `sh Start-Library.sh` as the always-works route |

## Windows and Linux on GitHub Actions (16 November 2026)

Workflow `.github/workflows/pack-test.yml` builds a partial pack (water + Python docs ZIMs, 3 Hesperian PDFs, map assets, place index, Windows/Linux readers, llama.cpp, E4B), signs it with a throwaway key, and runs the launchers. Windows tests run in Windows PowerShell 5.1.

| Check | Windows x64 (Server 2025, 4 vCPU) | Windows ARM64 (Win 11) | Linux x64 (Ubuntu) |
|---|---|---|---|
| Verify GOOD; detects a changed byte; Verify.bat double-click route | PASS | PASS | PASS (via `sh`, exec bits removed) |
| Start-Library: START-HERE, kiwix-serve (needs ICU DLLs), ZIM alias, search, PDF | PASS | PASS | PASS |
| Map page, packed fonts (Range 206), place index | PASS | PASS | PASS |
| Library bound to 127.0.0.1 by default; `--share` reachable on the LAN address | PASS | PASS | not run |
| Start-AI: E4B (text only) loads and answers "New Delhi" | PASS: ~27 s load, prompt 15.6 / gen 6.6 tok/s | PASS: ~39 s load, prompt 23.9 / gen 6.2 tok/s | PASS |

Bugs found by these runs: Windows kiwix-serve missing its ICU DLLs (fixed in the spec); `timeout` fails without a console (replaced with `ping`). Test-harness issues (not product bugs): PowerShell 7 to 5.1 hand-off, Range header in PS 5.1, `cmd /c` quote stripping.

## Desktop map place search (16 November 2026)

`scripts/make_places.py` turns GeoNames India (CC BY 4.0) into `places.tsv` (557,822 entries: towns, villages, hospitals, clinics, stations, airports; 26.6 MB, loaded on first search). Tested offline: "Varanasi", "Leh", "Kochi", "Tirupati", "hospital" give sensible top results; clicking flies to the place and drops a pin. Missing sprite icons now draw as a grey dot.

## Not yet built

- Windows launchers and `README.txt`/`CREDITS.txt` are now written (16 Nov) but untested on Windows.

## Clean-up done

- the Linux ARM64 test server: `~/offline-pack-test` deleted; no processes or ports left; free disk back to 15 GB; all 11 containers running as before.
- Mac: all test servers and torrent clients stopped. `aria2` and `transmission-cli` remain installed via Homebrew (approved).

## Final pre-release check (16 Nov 2026), build Estudely-Ark-v1.0-2026-11

Found and fixed before signing:
- The front page said "Release v1 test build (not for distribution)" (the spec's default label). The build now passes the release name: "v1.0, November 2026".
- The phone maps were data version 260714 (July), but the bundled Organic Maps app (2026.11.11-39) expects 261110. Re-downloaded all 34 India regions plus World and WorldCoasts at 261110 (1.66 GB). Every size matches the app's own `assets/countries.json`, which is saved as [`research/om_countries_261110.json`](../research/om_countries_261110.json).

Checked on the rebuilt pack (32,018,016,876 bytes, 1,119 files, test-signed):
- Verify: signature GOOD, 1,119 files OK.
- 41 upstream SHA-256 values match (32 ZIMs, models, Organic Maps APK, miniserve), plus 93 upstream sizes.
- Kiwix programs match the mirror MD5s. The Kiwix Android APK matches GitHub's SHA-256 for the v3.14.1 universal standalone build (the .md5 on the Kiwix server is stale). llama.cpp b12379 (10 archives) and miniserve 0.35.0 (6 builds) match GitHub release digests.
- All 450 PDFs open in PDFKit and pass a full `pdftotext` run with no errors.
- `pmtiles verify` passes on the desktop map (zoom 0-14, India bounds).
- Offline (sandboxed) library: 32 ZIMs served, all 69 catalogue links open, full-text search works, map Range requests return 206, place index and phone map folder are served.
- File names: no Windows-illegal characters, reserved names, case collisions or non-ASCII. Longest path 142 characters.
- No personal data, local paths, private keys or stray files.
- Test torrent: 61,757 pieces of 512 KiB, 3.47 MB torrent file, built in 34 s.
- README named the wrong phone folder. The bundled web APK is `app.organicmaps.web` (checked in the APK's manifest and in Organic Maps' build.gradle at tag 2026.11.11-39-android), so the folder is `Android/data/app.organicmaps.web/files/`. Fixed, and README now suggests copying over USB from a computer when the phone's file app is blocked from Android/data.
- `make_torrent.py` now refuses to build unless the pack is signed with the given release-key fingerprint and the signature verifies (tested: wrong key, missing flag and edited manifest are refused).
- Still untested: Android sideload (copying into `Android/data/app.organicmaps/files/`), macOS Gatekeeper on a clean Mac, and a Windows volunteer.

## v1.0 release torrent (published 16 Nov 2026)

- Signed by Aman's release key `SHA256:PAm9fPRpBLPaPXZVXO3g+ixxl4QW/LSjIhvWDe7uZ4E`. Verify: GOOD, 1,119 files OK. The key comment (computer name) is not in the pack.
- `release/Estudely-Ark-v1.0-2026-11.torrent`: v1 `e2b95e10be196280c33fe85cb7c679f77f906fb5`, v2 `926678ea8c7523abf6104605ca16a72adb8df5bfd49e471cd83b8b30147271d3`. 61,757 pieces of 512 KiB. The canonical record of this torrent (SHA-256, info-hashes, magnet, trackers, web seed, creation date) is `release/Estudely-Ark-v1.0-2026-11.torrent.json`; `scripts/sync_torrent.sh --check` verifies the release, Android and site copies and the magnet in `site/public/index.html` against it.
- Trackers: opentrackr, open.demonii.com, torrent.eu.org, open.stealth.si, exodus.desync.com. Web seed `https://archive.org/download/estudely-ark-v1.0-2026-11/`. Changing either means a new torrent and new hashes.

## v2 Android prototype (16-17 Nov 2026)

Code: `android/` (Java, AGP 9.4.1, Gradle 9.9.1, compileSdk 36, minSdk 26; libkiwix 2.7.0, libtorrent4j 2.1.0-39, BouncyCastle 1.86). Built on the build machine with `scripts/android_sync.sh`; emulator helper `scripts/android_emu.sh`. The prototype debug APK connected directly to the test seeder. It was a local test artifact and is no longer available here.

| Test (emulator, Android 16 x86_64) | Result |
|---|---|
| Signature check (JVM unit tests on the real v1.0 manifest): valid passes; changed manifest byte, changed signature byte, other key, wrong namespace all rejected; built-in key fingerprint = release fingerprint | PASS (6/6) |
| libkiwix opens a ZIM and the WebView renders it with the network off (Gardenology, 44,083 articles; Food Preparation) | PASS |
| Torrent download of only the Food module + signed manifest (210.5 MB), with the always-on seeder as a direct debug peer | PASS, 27 s; no other files or pad files written |
| Same, with no direct peer (public trackers/DHT only, like a stranger's phone) | PASS after fix, 147 s |
| Downloaded module verified against the signed manifest inside the app | PASS (signature GOOD, 2/2 files) |
| **Real phone** (a Pixel 9a, Android 17, arm64): Food module via public trackers only, app in the background behind another app, as a foreground service | PASS, 78 s, 2 seeds (the always-on seeder over uTP, a Mac over home Wi-Fi); signature GOOD, 2/2 files |

Findings for the real app:
- **libtorrent4j 2.1's `SessionManager.download(TorrentInfo, ...)` drops the torrent's trackers and web seeds** (libtorrent 2.1 keeps them outside `torrent_info`). Without a fix the app announced to no tracker and would never use the Internet Archive web seed. The prototype re-reads `announce-list`/`url-list` from the .torrent and adds them to the handle.
- Android blocks route enumeration (`enum_route ... Operation not supported`); libtorrent handles it by keeping wildcard sockets, and IPv4 announces work. IPv6 announces are skipped ("unreachable") on the emulator.
- uTP (BitTorrent over UDP) connections dropped repeatedly on the emulator, but worked fine on the real Pixel (the always-on seeder served the whole module over uTP). Treat it as an emulator networking artefact.
- **Android freezes a background app and cuts its network** (Pixel 9a: `ActivityManager: freezing` about 75 s after leaving the screen; connections failed with "Operation not permitted"). Downloading and seeding must run in a foreground service (prototype: `DownloadService`, type `dataSync`). Android 15+ limits `dataSync` services to about 6 hours a day, so long-term seeding needs a different plan (for example seed only while charging on Wi-Fi, in shorter sessions).
- **The Internet Archive web seed fails inside libtorrent4j on Android**: HTTPS connections to archive.org fail with `asio.ssl init fail (BIO routines)` (Pixel 3/3, emulator too). It isn't the certificates: pointing `SSL_CERT_DIR` at Android's store (`/apex/com.android.conscrypt/cacerts`, 149 certs) didn't change it; the error is in the OpenSSL 3.5.5 set-up inside libtorrent4j's Android build. **Workaround, tested 17 Nov:** after 45 s without progress the app fetches the missing wanted files from the web seed with Android's own HTTPS, then libtorrent re-checks them against the torrent hashes and seeds them (`LibraryEngine.fetchFromWebSeed`). Web-seed-only test on the emulator: FINISHED in 282 s (including the 45 s wait), signature GOOD, 2/2 files.
- Files the shell creates under `Android/data/<app>` aren't readable by the app on Android 16; the prototype keeps the pack in internal storage. Exposing the library to other apps (file managers, Kiwix) needs a decision for the real app.
- PDFs inside some ZIMs (zimgit) can't be shown by a WebView; the real app needs a PDF viewer.

### Real app, stages 2–3 (emulator, 17 Nov)

Library screen (pick modules, sizes, free-space check, "Free space" removes unticked modules), foreground download service, module screen, ZIM reader, PDF viewer, map viewer. All on the `ark-test` emulator.

- **Web seed with a network cut**: Food + Map (2.8 GB) fetched with the web seed only. Wi-Fi and data cut for 15 s at 487 MB into the 2.6 GB map file; the fetch logged the errors, waited, and resumed with a Range request (no restart from 0). The rest of the file arrived later, in spite of another connection drop.
- **Crash found and fixed**: libtorrent4j aborted (`Scudo ERROR: invalid chunk state`, in its hashing thread) 7 s into `forceRecheck` of files replaced while the torrent was paused. Now the session stops, resume data is deleted, files are fetched, and the session restarts and checks the disk from scratch. Tested: deleted one Food ZIM, fallback fetched it (112.5 MB), restart check, Verify GOOD; no crash. Full start-up check of the 2.8 GB on disk: under 10 s.
- **Verification**: signature GOOD with the built-in key; Food 2/2 files, Map 31/31 files OK (SHA-256). Modules found incomplete on disk lose their verified mark and are checked again after download.
- **Map viewer offline** (Wi-Fi and data off): first attempt showed an empty map. Cause: WebView applies the Range header itself to intercepted responses, cutting our 206 bodies again ("Failed to fetch"); handing it the whole file doesn't work either (it sizes the file with an int). Fixed with an injected fetch wrapper (`ark-range` query parameter). Now tiles at all zooms, fonts, place search ("Shimla": 7 results, zooms to 3 km scale) all work offline. The viewer's "Back" link closes the map.
- **ZIM reader**: Gardenology opens, full-text search ("tomato") lists results, articles and images load.
- **Not yet tested**: a PDF inside a ZIM (no PDFs in the Food archives); real-phone runs of the new build; `onTimeout`.

### Stage 4: sharing (emulator, 17 Nov)

- "Share with others on Wi-Fi while charging" switch on the library screen, **off by default**. On: a platform JobScheduler job (no AndroidX) every 30 min, unmetered network + charging, persisted across reboots; sessions of up to 9 minutes.
- The job also checks the conditions itself every 5 s: a job started with `cmd jobscheduler run` kept running after the charger was pulled even though the scheduler marked CHARGING unmet, so the app doesn't rely on the scheduler alone.
- Tested: pulled charger → sharing stopped within 5 s; Wi-Fi off → stopped; mobile data only → session refused to start; `jobscheduler stop` → engine stopped; starting a download while sharing → sharing paused, download took over, then finished and verified.
- Upload count (`allTimeUpload`) is saved and shown on the library screen. **Not yet tested**: actual uploading to a peer (nobody on the emulator's network needed data; the always-on seeder already has everything).
- Title bar removed (NoActionBar theme, light and dark); the module screen shows its own heading.

### Pixel 9a, Android 17 (17 Nov, new build)

Phone on a second machine (USB), on mobile data (Wi-Fi on but not connected). 

- Install over the prototype: fine; the earlier Food files were kept.
- Food (files already on the phone): engine start, libtorrent check from disk, signature GOOD with the built-in key, 2/2 files OK. No crash. Almost no mobile data used.
- **Not yet done on the phone** (need the phone's screen): map, ZIM search, PDF in a ZIM, the sharing switch and job (would refuse on mobile data), the web-seed fallback with its restart check.

Pixel run with Map, Health, Computing and Food selected (5.6 GB, Wi-Fi, 17 Nov), bugs found and fixed:

- **Selection change ignored**: resume data saved for the Food-only run kept its file priorities, overriding the new selection after libtorrent loaded it; the status said "100% of 0.2 GB" and nothing downloaded. Worse, the old completion test (`totalWanted`) said "done", so the app verified four empty modules (0/444, 0/31, 0/14 files). Fixed: completion and progress come from per-file progress; resume data saved for a different selection is dropped (check from disk instead).
- **Web seed failure ended the download**: see below; now logged, and the download carries on with peers. The web seed is probed with a 1-byte request before the session is stopped.
- The always-on seeder delivered about 3 MB/s to the Pixel (seeder log 04:58 UTC).

**Internet Archive item went dark (17 Nov, after the morning MD5 check passed 1,122/1,122):** `archive.org/metadata/estudely-ark-v1.0-2026-11` reports `"is_dark": true`, the details page is 404 and every file 403. The torrent's web seed is unusable until Aman sorts it out with IA. Peers (the always-on seeder, the Mac) still work.

**Native crash, root cause narrowed (17 Nov):** the Scudo "invalid chunk state" abort came back on the Pixel 8 s after every engine start while pieces were arriving (twice), with two threads freeing the same address at once. Not the file swap (no swap happened), not libkiwix (the prototype loaded it too and ran fine), not only the HTTPS web seed (removed from libtorrent; still crashed). The emulator crash's backtrace ran from an asio thread pool (libtorrent's disk/hash pool). With `SessionParams.setPosixDiskIO()` (no pool) the same Pixel run passed 75 s and kept downloading. libtorrent no longer gets the HTTPS web seed either (its bundled OpenSSL fails on Android anyway); the app's own HTTPS fallback uses it.

**Pixel 9a, Android 17, readers and sharing (17 Nov, 12:00):** with the POSIX disk build the download ran about 40 min (to 1.6 GB of 5.6 GB) with no crash; it was stopped when the phone fell back to mobile data (no data used: no peer by then). New: downloads wait for Wi-Fi unless "Download over mobile data too" is ticked (off by default); tested on the emulator (Wi-Fi off → "waiting", back on → resumed, Computing 14/14 verified).
To avoid a 5.6 GB download, the readers were tested with small files copied over USB and opened by debug-only intents (`openMap`, `openPdf`, `openZim`):
- Map: a 2.5 MB Shimla extract of `india.pmtiles` with the full viewer. All map and font reads went through the `ark-range` wrapper as 206, no errors on Android 17's WebView; place search ("Shimla", 7 results) and zoom to 3 km scale with detailed tiles.
- PDF: a Hesperian chapter (1 MB) renders sharply and scrolls.
- ZIM: Gardenology full-text search ("tomato") lists results.
- Sharing: turning the switch on made Android start the job by itself (no forced run) on Wi-Fi + USB power; a simulated unplug stopped it ("Charger or Wi-Fi gone"); battery state restored. Switch turned off again afterwards (job cancelled), test files removed; Food stays on the phone (226 MB).
- Don't use `uiautomator dump` on this phone: it can clash with other UI automation on a shared phone.

**Emulator end-to-end download, Repair (627 MB), 17 Nov 12:06–12:12:** with Food, Map and Computing already on disk; selection change → check from disk → peers only (archive.org web seed probed, 403, logged, carried on without restarting) → Verify Repair: signature GOOD, 3/3 files OK. No crash (POSIX disk I/O build). About 6 minutes.

**Seeder review (read-only, 17 Nov):** not the bottleneck. It has sent 3 MB/s and 1.6–1.9 MB/s to the Pixel; load 0.7, 19 GB memory available, disk I/O pressure under 0.4%. The slow and dropped periods match the Pixel's Wi-Fi falling back to LTE. `ionice -c 3` in the start script has no effect (the volume's I/O scheduler is `none`); harmless, left as is. No change made or needed.

### Release build and Android's time limit (emulator, 17 Nov)

- Release build: app ID `cc.esdy.ark` (debug builds are `cc.esdy.ark.debug`, so both install side by side), version 2.0. One APK per ABI (arm64-v8a 76 MB, armeabi-v7a 69 MB, x86_64 75 MB; 32-bit ARM added for low-cost phones) plus a universal APK (207 MB; libkiwix's 32-bit x86 libraries left out, libtorrent4j has none). Version codes 2000 (universal), 2001-2003 (per ABI). Signed only when the maintainer's properties file exists (`~/.estudely/ark-release.properties`, `-ParkSigning=` or `$ARK_SIGNING`); otherwise unsigned. A test-signed (debug key) x86_64 release APK installed and ran; the debug intents (download, openPdf) did nothing, as intended.
- `onTimeout` (data_sync_fgs_timeout_duration shortened to 60 s on the emulator, restored afterwards): the service stops within a second, posts "Download paused. Android limits background downloads. Open Estudely Ark to continue.", and opening the app continues the download by itself (Android resets the budget when the app comes to the front). Notifications need the POST_NOTIFICATIONS permission, which the app asks for when the user taps Download.
- **Sharing uploads for real (emulator, 17 Nov):** the debug app shared Repair (verified) in a sharing session; a libtorrent client on the Mac with no trackers, no web seeds and no DHT connected only to the emulator (adb forward + SSH tunnel) and downloaded all of Repair, 626.6 MB, in 45 s (up to 17.6 MB/s), every piece hash-checked. The app recorded 626,655,232 bytes uploaded ("shared" on the library screen).
- Bug found and fixed: a force-stop cancels scheduled jobs, so sharing stayed "on" with no job. The app now re-schedules the sharing job whenever it opens with sharing switched on.
- UI polish (17 Nov): progress bar and "Downloading: X of Y" per module; first-run hint when nothing is ticked; messages in plain English ("Checking the files already on this phone", "Internet Archive copy not available; carrying on with other copies", "Computing: signature GOOD, 14 file(s) checked, all good"); release builds show only the latest message instead of the developer log. Tested on the emulator (Computing download, no crash). App name and icon unchanged, pending Aman.


## Android 2.0.1 Bookshelf redesign (17 Nov 2026)

Aman chose Option B from the interactive shortlist. Implemented as native Java views: cover-based library; available/saved subject catalogue; draft choices separate from saved/download selection; live progress dial and per-subject download rows; persistent manual pause/resume; native settings and storage sheets; matching subject and reader controls; system dark mode and larger-text bookshelf layout.

Workstation `ark-test` emulator, Android 16 x86_64: existing Repair and Computing subjects remained ready (738 MB total). Passed subject filtering/selection, selected-byte total, Wi-Fi-only waiting with no new subject downloaded, pause/resume controls, and pause preserved after force-stop/reopen. Settings switches work; no subject deletion was performed. At font scale 1.4 the bookshelf uses one column and the catalogue/footer stay reachable; system dark mode works. Real local Computing archive opens and Bash full-text search returns results and opens an article.

Automated checks: 13 JVM tests passed (4 catalogue, 6 signature, 3 selection-retention tests). Debug APKs, all four unsigned release APKs, and the Play app bundle built. Preview package is separate (`cc.esdy.ark.debug`); release signing and publication have not been performed. Additional reader fixture checks are recorded with the preview artifacts.

Map check completed afterwards (emulator, debug 2.0.1): the map opens under the new "Map of India" toolbar, tiles draw, the toolbar back button returns to the bookshelf, no crash. Leftover: the map page's own "← Back" link now duplicates the toolbar's back button. PDF reader: 12-page fixture renders, next/previous page controls work.

## Android 2.0.2 reader/settings fixes (17 Nov 2026)

These changes are folded into 2.1 rather than released separately. On the `ark-test` Android 16 emulator: System/Light/Dark selection applies without restarting; reading text size persists; DevDocs uses the full phone width with one article scroll and a separate full-screen Contents panel; dark theme also covers archive pages (including DevDocs' `color-scheme: light only` override); freeCodeCamp works after enabling DOM storage. About, signing-certificate fingerprint, credits and licences open correctly.

The library re-check was tested by changing one byte in the DevDocs Bash archive without changing its length. The check removed Computing from the ready shelf; Resume let libtorrent fetch the damaged piece again, and Computing passed 14/14 files. The repaired archive's SHA-256 exactly matched its original (`ea4afb04…`). Release lint and debug/release builds passed at that checkpoint.

## Android 2.1 SD-card storage (17 Nov 2026)

Implementation: app-specific internal/removable roots (no storage permission); a foreground move service with notification, progress and cancellation; copy-time and read-back SHA-256 checks; durable journal plus hash manifest and directory/fsync barriers; background crash recovery that validates the active tree before deletion; no-follow symlink handling; downloads, sharing, removal and reading blocked while moving, recovering or the configured card is absent. FAT32's 4 GiB file limit is checked conservatively for removable cards. The phone-selectable v1 files fit it (largest 3.57 GB decimal).

Automated checks at the device-test checkpoint: **27 JVM tests, 0 failures/errors**, including 14 move tests (nested move, cancellation, insufficient space, pre/post-commit recovery, unavailable storage, truncated target, inconsistent/malformed journal, commit failure and symlink sentinel). Release lint completed with no errors. A final review subsequently moved startup recovery off the UI thread and tightened post-recovery success checks; the clean rebuild after that refactor is recorded below only when available.

Real UI/device sequence on `ark-test`, Android 16 x86_64, using the existing 738 MB Repair + Computing library and a temporary 2 GB FAT32 card (`0000-0000`):

1. **No card attached:** storage screen says so and offers no fake target. Existing library remains ready.
2. **Phone → SD:** Android exposes the card with no permission prompt; move completes through the foreground service. `storagePath` points to the SD app folder and the internal pack folder is gone. Log: `Library moved to SD card`.
3. **Cold start and signed verification on SD:** Repair signature GOOD, 3/3 files; Computing signature GOOD, 14/14 files; UI says "2 subjects checked against the signed file list. All good." DevDocs C opens from the card, full-width article, dark theme, larger text and Contents all work.
4. **SD → phone:** `storagePath` returns to internal storage and the SD app folder is empty. SHA-256 after returning exactly matches the pre-move values: manifest `b7ad6a2136ffd6c93c5be2844e5e601d81f117476b1ab3fa0cb40b5b10f3a5fb`; DevDocs C `5b5c00cd83c0cbfc7e89220721afbbc15ce82210d62229ac3639a169a3352431`.
5. **Card removal:** after moving to SD again, rebooting without the card shows "SD card unavailable" and explains that saved subjects were not deleted or replaced. No internal pack directory is created and no fallback download starts.
6. **Reattach and restore:** rebooting with the same card restores access; moving back to phone storage succeeds and both independent hashes again match the originals.

This is emulator evidence, not a physical SD-card endurance/removal test. Simulated journal/crash states are covered in JVM tests; an actual phone power cut during a move remains untested. The temporary card image is a test artifact, not part of the app or release.


## DevDocs phone layout, second pass (18 Nov 2026)

Aman's 17 Nov phone screenshot (DevDocs C, `bsearch`, before the first fix) showed the sidebar taking half the screen and code broken one word per line. The first fix gave the article the full width, but code inside the C declaration tables still had only 238 of 412 px and wrapped word by word. Second pass (`ZimWebClient.PHONE_LAYOUT`): code keeps its lines and indentation and scrolls sideways; tables holding code stack their cells (code full width, "(1)" / "(since C11)" labels under it); article text 1rem instead of DevDocs' 0.875rem (the reader text size still scales it); Contents rows at least 44 px and the panel opens on the current page's entry; attribution URLs no longer stick out.

Tested in **desktop Chromium**, not Android WebView: the release DevDocs archives were served by `kiwix-serve` (offline sandbox) through a loopback proxy that inserts the app's `PHONE_LAYOUT` string from the Java source right after `<head>`, as the app does. At 412 px: 48 pages (index, first, middle and last linked article of each of the 12 DevDocs archives); 47 had no page-wide overflow and the phone layout applied; SQLite's `keyword_index` is a dead link inside the archive (404). At 360 and 412 px, C/Python/HTTP/SQLite samples: no overflow, all code blocks within the screen. Arch Wiki and freeCodeCamp unaffected. Every archive's HTML has a literal `<head>`, so the injection lands inside it. `:has()` needs WebView 105+; older WebViews fall back to the first fix's scrolling table.

**Real phone (18 Nov):** debug 2.1 built on a second machine (own JDK 21 and SDK 36 in `~/estudely-android`; unit tests 27/27) and installed on Aman's moto g52 test phone (LineageOS, Android 16, arm64, wireless adb), DevDocs C opened through the debug `openZim` hook, dark theme. Full-width article; Contents full screen with 44 px rows and centred folder arrows, Algorithms expands, `bsearch` opens; declarations keep their layout, each code block swipes sideways on its own (the page doesn't move), "(1)" / "(since C11)" under each; the empty header cells that showed as grey boxes are hidden. Not tried on the phone yet: the Larger text sizes, light theme, other DevDocs archives.

## Android 2.1.1 document viewers (moto g52, 18 Nov 2026)

Debug 2.1.1 built on a second machine and installed beside the signed release on the moto g52 (LineageOS, Android 16, arm64, wireless adb). The phone was on the launcher; the test app was removed afterwards and the release app left installed.

PDF viewer, real Hesperian chapter (`en_hcwb_2000_07.pdf`, 12 pages), opened through the debug `openPdf` hook:

- Renders two pages at once, sharp at 1x; the −/+ buttons step 1x → 1.5x → 2x → 3x and back, double-tap toggles 1x/2x, and a zoomed page pans sideways while the list still scrolls vertically.
- Page arrows move the counter (checked 1 → 3 → 5). Pages render on a background thread; no jank or crash while paging or zooming.
- **Bug found and fixed:** the remembered page was saved (`pdf-positions.xml` held `2` for page 3) but never restored — `applyWidth()` calls `notifyDataSetChanged()`, which discards the `setSelection()` made in `onCreate`. The jump now runs in `pages.post()` after the width is applied. Retested: page 5, Home, force-stop, reopen → "Page 5 of 12".
- Pinch zoom, later with rooted debugging: injected real multitouch through the goodix touchscreen (`sendevent`, adb root). Two fingers 200 px apart spreading to 600 px magnified page 2 to about 3x (page wider than the screen, right edge cut); pinching back from 600 px to 200 px returned it to 1x with both pages visible again. Single-pointer injection was checked first (tapped Next page, 1 → 2).

Archive titles: with the real signed `MANIFEST.tsv`, `MANIFEST.tsv.sig` and `devdocs_en_c_2026-10.zim` placed as a downloaded Computing subject, the list shows **C Docs** from the ZIM's `Title` metadata (with `2026-10` in the detail line) instead of the file-name label. Opening it shows the same title in the reader toolbar, the full-width DevDocs layout and the Contents button.

Automated: 27/27 JVM tests, debug lint 0 errors (33 warnings). The initial signed APKs predated this fix. [Version 2.1.1](https://github.com/amanverasia/estudely-ark/releases/tag/v2.1.1) was published on 18 November 2026.

## ZIM reader: PDFs and the zimgit search crash (moto g52, debug 2.1.1, 18 Nov)

Tested with the real `zimgit-food-preparation_en_2025-04.zim` (93 MB, 17 PDFs inside, no title index):

- **A PDF tapped inside an archive opens in the PDF viewer** ("Food Preparation (1).pdf", 44 pages), so the existing link hand-off (`shouldOverrideUrlLoading` → `openPdf`) works on a real phone, not just the emulator.
- **Bug found and fixed: searching such an archive failed with libzim's raw error "Cannot get entry for end iterator".** Libzim's Java iterators report `hasNext()` on an empty result set and then throw while fetching the entry; zimgit archives have full-text results that behave this way and no title index at all. `ZimActivity` now treats that exception as end-of-results, logs it, and shows "Nothing found. Try another word."; search results that are PDFs also open in the PDF viewer instead of a blank WebView.
- Regression: DevDocs C search still lists and opens results ("bsearch" → Algorithms, qsort_s, stdlib.h) — the handling fix only changes the broken-archive path. The food-prep archive's full-text index itself returns zero matches for common words ("bread", "jam") in libzim too; that is the upstream archive's index, not the reader.
- Not testable with pack archives: a *search result* that is a PDF (the zimgit full-text index returns nothing to list). The route is one new branch in the result click: check the entry's mimetype is `application/pdf` and hand it to the PDF viewer, same as the link path tested above.

Fix is in `ZimActivity`, committed after v2.1.1 was published, so it ships in the next version.

## Android 2.1.2 search and DevDocs fix (moto g52, 18 Nov 2026)

Debug 2.1.2 built on a second machine (JDK 21, SDK 36) and installed beside the signed 2.1.1 release on the moto g52 (LineageOS, Android 16, arm64, wireless adb). Unit tests 27/27, release lint 0 errors (33 warnings); version codes 2120-2123.

- Opened `zimgit-food-preparation_en_2025-04.zim` (93 MB, no title index) through the debug `openZim` hook. Searching "bread" shows "Nothing found. Try another word." instead of libzim's "Cannot get entry for end iterator"; no crash in logcat.
- Tapped the "Philmont Trail Cookbook" PDF (44 pages): it opens in the PDF viewer; the + button zooms the page.
- DevDocs C search "bsearch" still lists Algorithms, qsort_s and Standard library header <stdlib.h>; opening Algorithms renders. Its overview table now shows `qsort`, `qsort_s` and `(C11)` on separate lines instead of `qsortqsort_s`; the same rule covers See also rows.
- Signed release check (Aman signed with `scripts/sign_apk.sh`, 18 Nov): all five SHA-256 sums pass; APK and AAB certificates are Aman's `9cf9432f…447d`; `jarsigner -verify` passes on the AAB. The signed arm64 APK installed over 2.1.1 on the moto g52 (2112 → 2122, 2.1.1 → 2.1.2) and launched without a crash; logcat clean. Reproducibility (arm64 APK only; the other ABIs were not re-checked): `apksigcopier` 1.1.1 on Python 3.12 copies the signature onto the unsigned build from a second machine and the result is byte-identical to the signed APK (`compare` passes). Run under Python 3.15.2 the same tool reports a false `CHUNKED_SHA512 digest mismatch`: it writes the three v1 signature entries without the UTF-8 name flag (0x0800), the only bytes that differ. Use an older Python (3.12 here) for this check.

## Android 2.1.3 background search, iterator fix, and map range cap (8 Dec 2026)

Built on a second machine (JDK 21, SDK 36; version codes 2130–2133): **34/34 JVM unit tests** pass (including new `PackWebClientTest` and `ZimWebClientTest`), debug & release lint **0 errors** (33 warnings).

- **Root-cause fix (`ZimActivity`):** `SearchIterator.next()` in `libkiwix:2.7.0` returns the current `Entry` and advances the iterator; calling `it.getTitle()`/`it.getPath()` after `it.next()` skipped the top match and threw checked `java.lang.Exception: Cannot get entry for end iterator` on the last match. `ZimActivity.find()` now reads from the returned `Entry` (and disposes `Query` + guards `Searcher`/`Search`/`SearchIterator` in `finally`).
- **Emulator verification (Android 16 x86_64, `2.1.3-debug` / `2133`, offline fixtures):**
  - About screen shows `Version 2.1.3-debug (2133)` matching the installed ABI split `versionCode`.
  - Opening `ZimActivity` deleted a 3-day-old `stale_old.pdf` in `cache/zim-pdf/` while keeping `fresh_keep.pdf`.
  - Python DevDocs (`devdocs_en_python_2026-10.zim`): `asyncio` and `dict` each returned 4 full-text results and opened articles without UI freeze.
  - `zimgit-water_en_2024-08.zim`: `"water"` returned its indexed `home` entry, `"zzzznoresult"` showed `"Nothing found. Try another word."`, and tapping an embedded PDF copied `files_Water__1_.pdf` (117,197 bytes, no `.tmp` left behind) in the background and opened `PdfActivity` (`Page 1 of 4`).
  - `PdfActivity` regression (`en_wtnd_2025_01.pdf`): Next to page 3, `+`/`−` zoom, and restoring `Page 3 of 16` on reopen all pass.
  - Offline Map of India (`delhi.pmtiles`, 34.4 MB > 32 MiB cap, packed `fonts/glyphs.bin`): renders Delhi tiles and labels cleanly (`state {"err":"","w":411,"h":783,"gl":true,"bar":10}`, 8 HTTP `206` responses via `ark-range`).
  - Three open → search → Back cycles kept the same process alive with **0** iterator errors/warnings, crashes, Scudo aborts, or ANRs across 19,855 logcat lines.

## Next features: library-wide search and continue reading (8 Dec 2026)

Branch `next/android-features`, built on a second machine (JDK 21, SDK 36): **42/42 JVM tests** pass (new `ReadingHistoryTest` 4, `LibraryEngineTest` 3), debug lint 0 errors. Verified on the `ark-test` emulator (Android 16 x86_64, `ark-test` AVD created for this) with a real `devdocs_en_python_2026-10.zim` placed as a saved subject.

- **Library-wide search** (`LibrarySearchActivity`, `ZimSearch`): bookshelf search bar → one search across every READY archive, each opened, searched and closed in turn on a worker thread. "asyncio" gave 8 results from the Python Docs archive, grouped under the subject, with progress ("Searching 1 of 1 subjects…") and a final count; tapping a result opened that exact article in `ZimActivity`. PDF results are skipped (they need extracting before they can open).
- **Continue reading** (`ReadingHistory`): the reader records the article on screen (archive path, title, entry path) in the `library` prefs, one entry per archive, max 20. The bookshelf shows the three newest with a "Continue reading" section; tapping reopens the exact article. Verified in-session: reader → back → row appears/updates without restarting the app. `LibraryEngine.moveLibrary()` rewrites the saved paths after a move.
- The bookshelf only rebuilt on library state changes, so a returned-from reader did not refresh the row; `MainActivity.onResume` now compares a cheap history token and re-renders.

## Import from USB or SD card (8 Dec 2026)

Aman answered the design's open questions (strict full-pack match, never unsigned, subjects only, nothing pre-checked, Settings + empty Library, always read back, cloud pickers with a warning, release the grant): see `docs/IMPORT-FROM-STORAGE.md`.

Implemented `PackImport` (pure Java: signature pinning, strict manifest validation, torrent compatibility, planning, copy), `SafPackSource` (read-only SAF tree), `ImportService` (foreground copy), `LibraryEngine.torrentIndex/importAllowed/markImported`, the subject sheet and progress in `MainActivity`, and the manifest service entry. Built on a second machine: **75/75 JVM tests** (34 new: manifest, plan, copy, SSH fixture), debug lint 0 errors.

Emulator (Android 16 x86_64, `ark-test` AVD created for this) with a fake unsigned pack in `Download/ark-drive` holding `MANIFEST.tsv` one folder down: picking the wrapper folder found the pack root, read both files through the document provider, and rejected the signature with "This folder is not a verified Ark pack" ("Last unit does not have enough valid bits"). A successful drive import was not exercised here (no signed pack on the emulator's storage); the copy, skip, adopt and failure paths are covered by the JVM tests with a file-backed source, and the same copy pipeline later ran end to end with the real signed manifest over phone-to-phone (see the two-emulator section below).

**Bug found and fixed while testing:** `DocumentsContract.getDocumentId()` throws for a tree URI, so listing the picked folder's own children always failed and every drive showed "No pack found". `SafPackSource.childrenOf()` now falls back to `getTreeDocumentId()` for the tree root.

## Phone-to-phone sharing and local library server (8 Dec 2026)

Aman answered the design's questions (HTTP over Wi-Fi, 6-character code, chosen subjects, sharing allowed on battery, laptop download index, no BitTorrent mode, restart the current file, keep serving): see `docs/PHONE-TO-PHONE.md`.

Implemented `PackServer` (pure Java HTTP server: token pairing, manifest/signature, `list`, files with HEAD and Range, index page), `HttpPackSource` (the `PackImport.Source` for another phone's server), `PackServerService` (foreground service + NSD advertisement, 10-minute idle stop), `NsdDiscovery`, the sender/receiver sheets in `MainActivity`, and `ImportService.startHttp` so both transports share one verified copy pipeline. Built on a second machine: **95/95 JVM tests** (20 new: `PackServerTest` 14, `HttpPackSourceTest` 6), debug lint 0 errors.

Emulator (Android 16 x86_64) with the Python DevDocs ZIM saved as a subject: sharing started from Library settings (code shown, server on port 8080), and from a second machine over `adb forward`: wrong token/root give 403; posting the code to `/pair` returns the session token; `/list` shows the shared file with its exact size; HEAD gives `Content-Length: 4775641` and `Accept-Ranges: bytes`; a 100-byte Range request returns exactly 100 bytes; the full download is byte-identical (SHA-256 `f9ac72bb…` matches the source ZIM). A real two-phone copy was not tested (the receiver needs a second device); the receiver's UI path is `HttpPackSource` + the already tested import pipeline.

**Bug found and fixed while testing:** `POST /pair` hung when the client kept the connection open, because the server read the body to EOF instead of `Content-Length` (curl timed out; the raw-socket unit test had half-closed the body, hiding it). The server now reads exactly the declared length, capped at 64 bytes.

## Full visual pass on the merged tree (8 Dec 2026)

`main` at the PR #2 merge (`6813602`), rebuilt on a second machine, fresh `ark-test` emulator (Android 16 x86_64). 29 screenshots walked end to end: bookshelf, library-wide search ("asyncio" → 8 grouped results), article open (renders cleanly), continue-reading row updates, settings sheet, share sheet + live sharing status (code + address), protocol re-checked over `adb forward` (403s, pairing, `list`, HEAD, 100-byte Range, full download SHA-256 `f9ac72bb…` match), receive sheet, system folder picker for import, Subjects / Downloads / About tabs, dark mode. About shows `2.1.3-debug (2130)` (no version bump in this batch, as intended).

**Bug found by the screenshots:** "Copy from another phone" with no phone in range showed "No sharing phone was found. Enter its address instead." with only a Cancel button — the "Enter address instead" row never rendered (`AlertDialog` with both `setMessage` and `setItems` drops the list). Fixed: zero phones → message plus an `ENTER ADDRESS` button straight to the address dialog; one or more phones → the plain item list as before. Rebuilt, re-shot, verified through to the address dialog. Suite stays **95/95, lint 0 errors**.

## Two-emulator phone-to-phone copy and 2.2 release fixes (8 Dec 2026)

Two AVDs on a second machine (Android 16 x86_64): `ark-test` as the sharing phone, a fresh `ark-recv` as the receiver, reaching the sender at `10.0.2.2` through an `adb forward` (non-loopback, so the same network policy as a real LAN). Sender library: the real signed `MANIFEST.tsv` + `.sig` from the Internet Archive item and all 14 Computing files (111 MB), each matching the manifest's SHA-256.

- **Bug 1 (blocker), fixed:** on the merged `main` build the receiver failed with "Cleartext HTTP traffic to 10.0.2.2 not permitted" (targetSdk 36 blocks plain HTTP by default), so phone-to-phone copy could never work. Fix: `res/xml/network_security_config.xml` permits cleartext; the content is protected by the pinned release key and per-file SHA-256, not by the transport.
- **Bug 2, fixed:** before showing the subject sheet, `HttpPackSource` sent one HEAD request per manifest entry (about 1,100), which kept the connect step silent for many minutes on the emulator link. It now reads the server's `list` once (sizes and presence), failure cached so an unreachable phone isn't retried per file. The server also no longer writes a body on HEAD 404 replies.
- **Message fix:** "Nothing to import" used to say every subject was already saved; an empty sheet actually means no subject is complete on the source, and it now says that (for both a drive and another phone).
- **Result:** connect → manifest verified → sheet shows "Computing · 111 MB · new" → Import → "1 subject imported." Receiver's 14 files all match the manifest SHA-256, no `.part` leftovers, bookshelf shows "1 subject ready · saved and checked", ArchWiki opens and renders.
- JVM tests: 97/97 (new: one list request answers sizes; HEAD 404 has no body). Lint: 0 errors.

## 2.2.1 import and offline-sharing fixes (8 Dec 2026)

Dry-running the Play foreground-service demo on `ark-test` (a second machine, Android 16 x86_64) turned up two bugs in v2.2; both are fixed and verified on `cc.esdy.ark.debug` (2.2.1, versionCodes `2210`–`2213`) starting from a clean `pm clear` state with no prior internet download:

- **Wrapper-folder SAF import (`MainActivity` + `ImportService` + `SafPackSource`):** selecting a parent/wrapper folder (`Download/ArkDrive`) that holds `Estudely-Ark-v1.0-2026-11/` previously failed on `Import` (`MANIFEST.tsv is not on the drive`) because `startImport()` passed the parent `importTree` instead of the resolved child root. Now passes `EXTRA_ROOT` and displays the resolved folder name (`Import from Estudely-Ark-v1.0-2026-11`), completing the 111 MB Computing import (`1 subject imported.`, bookshelf shows `1 subject ready · 111 MB saved`).
- **Import-only sharing and re-check (`PackImport`):** `PackImport.copy()` now writes verified `MANIFEST.tsv` and `MANIFEST.tsv.sig` atomically into `packDir` after copying each subject's files (not on failed or cancelled imports). On the import-only emulator state, **Share with another phone** starts `PackServerService` with a 6-character code, `Address: http://10.0.2.15:8080`, and live `Sharing at http://10.0.2.15:8080` notification, and **Check my library again** returns `Everything checks out` (`1 subject checked against the signed file list. All good.`).
- **Notification prompt (`MainActivity`):** shared `requestNotifications()` helper prompts on Android 13+ before starting `ImportService` or `PackServerService`.
- **Checks:** JVM tests 100/100 (new: `SafPackSourceTest`, manifest persistence + failure/cancel + `PackServer` onward-sharing in `PackImportCopyTest`); `lintDebug` and `lintRelease` 0 errors.

## Android releases 2.3 and 2.3.1 (9 Dec 2026)

- [2.3](publishing/release-notes-v2.3.md) added per-subject pause and resume, connection details and download speed in the notification. The signed x86_64 APK installed over 2.2.1 on the emulator.
- [2.3.1](publishing/release-notes-v2.3.1.md) corrected the nearby sharing address selection for Wi-Fi and hotspots. The signed x86_64 APK installed over 2.3 on the emulator. Replacing example IPs in test fixtures produced byte-identical unsigned APKs.
- For each release, applying the extracted signatures to all four unsigned APKs with `apksigcopier` yielded byte-for-byte matches with the signed APKs. These were checks of the project builds; the separate F-Droid rebuild is tracked in the [publishing checklist](publishing/CHECKLIST.md).

## Desktop launcher and verifier (15 Dec 2026)

On Apple Silicon, a partial build using the local Delhi prototype and two CI place
names contained 42 manifest files (371,896,286 bytes measured in that test build).
With network access restricted to loopback, the launcher waited for Kiwix and
miniserve on custom ports. WebKit showed the Hindi start page at 360 px, found
the water archive, displayed a sample phone address, searched the map and rendered
English and Devanagari labels near Chandni Chowk. The page made no non-local
requests and reported the lost connection after the launcher stopped.

With a temporary signing key, Verify detected a changed byte and accepted the
restored file. Without ssh-keygen it printed the same key fingerprint using
OpenSSL, checked all 42 files and exited 3 (authenticity unconfirmed).

## ZIM query lookup and media seeking (15 Dec 2026)

Android 16 x86_64 emulator, WebView 159.0.8154.58, a synthetic local ZIM opened with the debug `openZim` intent:

- A page fetched three entries with the same path. The reader found the exact `?edition=two` entry, decoded `?edition=three%20words` to match an entry with a space, and fell back to the base entry for an unknown cache-buster.
- With `ABCDEFGHIJ` as the resource, `bytes=2-4`, `bytes=7-` and `bytes=-3` returned `206` with `CDE`, `HIJ` and `HIJ` respectively and the correct `Content-Range`. The old debug app returned `200` and read past the end of the first range. WebView already skips to the start itself, so the response stream ends at the requested byte but starts at byte zero. An out-of-bounds request surfaced as a failed fetch in this WebView.
- A 15-second WAV reported 15 seconds seekable and `seeked` at 12.5 seconds after setting `currentTime` to 12.5. The previous debug app reported zero for both.

## Waiting for a download network (15 Dec 2026)

Android 16 x86_64 emulator, debug app, mobile data available and Wi-Fi-only downloads enabled:

- With Wi-Fi off, selecting Computing left a connectivity-constrained job waiting, no running Ark service and no torrent start. Force-stopping the app removed the job; reopening it restored the pending request without a notification prompt.
- With the app in the background, enabling Wi-Fi started the worker. Disabling Wi-Fi stopped it and left the job waiting again. Tapping Pause then removed the job and the UI showed “Paused by you” even after Wi-Fi returned. This exercised the handoff, not a full subject download.
- JVM tests cover the cost policy for VPN routes. Android's metered VPN flag is respected even when another network is available. A live VPN handoff was not tested.

## Android 2.4 release checks (15 Dec 2026)

- The release build passed 173 JVM tests. Debug and release lint reported no errors. Nine offline instrumentation checks passed on an Android 16 x86_64 emulator.
- On a fresh emulator in airplane mode, the signed 2.4 APK (2403) installed over the published 2.3.1 APK (2313). The original install time, dark theme and paused Food and growing download survived the update. Switching the app language to Hindi showed the same paused download in Hindi.
- A separate upgrade rehearsal with temporary signing keys kept the Python documentation archive, its SHA-256, a saved PDF page and subject selections. Search and reading worked offline. Checking all 482 book labels in English and Hindi found no non-empty files shown as `0 MB`.
- All four release APKs verified with the published certificate. Applying each signature to its unsigned build with `apksigcopier` reproduced the signed APK byte for byte. The signed universal APK measured 205,624,324 bytes (206 MB rounded). This comparison used the project builds, not an independent F-Droid rebuild.
- `bundletool` 1.18.3 validated the signed Play bundle (`cc.esdy.ark`, version code 2400). Its 200 original entries matched the unsigned build; only the three signing entries were added.

## Android 2.5 development: individual downloads and saved reading (15 Dec 2026)

Tested the development branch on a disposable Android 16 x86_64 emulator. This was a debug
upgrade rehearsal, not a signed release or a test on a physical SD card.

- 199 JVM tests passed with no skips. Debug and release lint each reported 0 errors and 13
  warnings. The English and Hindi resources matched for all 545 string/plural names and
  numbered format arguments. All 11 offline instrumentation checks passed, including a native
  torrent restart, signed book verification, same-length corruption, removal and private data
  deletion.
- The bundled v1 catalogue contained 450 PDFs, 32 ZIMs and one grouped India map. The sum of
  their manifest sizes was 15,482,891,841 bytes. With networking off, title search, subject
  and format filters, clearing an empty search, editing the cart and rotating the screen worked.
  A 7 MB starter-kit limit kept Python and Git and skipped SQLite. A saved Python archive was
  excluded on the next preview. A request larger than available storage returned all five picks
  to review.
- Installed over a debug build of 2.4 with dark theme, a paused Food and growing subject and
  reading history created with the debug reader shortcuts. The install time, theme and pause
  survived. The shelf withheld the unverified history entry. Review showed 4,775,641 bytes for
  Python Docs and 289,242 for *Where There Is No Doctor*, chapter 2 (5,064,883 total). The service
  checked these pre-positioned files against the signed manifest after Wi-Fi became available;
  this exercised the queue and verification, not a network transfer. Back offline, Continue
  reading reopened `array`, the PDF resumed at page 3, and a page 3 bookmark still opened there
  after reading page 4. Cancelling a full Health download kept the checked chapter and its progress.
- Created highlights with the native selection menus in a ZIM article and a PDF text view, added
  a note, and put both places in one named list. After restarting and moving the library to a
  virtual removable volume, both places opened with the highlights visible. With the volume
  unmounted, the note stayed accessible and the reader explained how to reconnect. Remounted,
  removed a highlight and deleted a list in Hindi, then moved the books back to phone storage.
  Clearing history, resetting automatic page positions and removing a book did not erase its
  bookmarks. A blank PDF page returned no selectable text.

## Android 3.0 release candidate (15 Dec 2026)

The upgrade target is 2.4 → 3.0. Versions 2.5–2.8 were development checkpoints. These
results cover the unsigned build and disposable x86_64 emulators, before release signing.

### Build

- 299 JVM tests in 47 suites passed with no skips. Debug and release lint each reported
  0 errors and 30 warnings. The English and Hindi resources matched for 928 strings,
  25 plurals and five arrays, including format arguments. Four non-translatable arrays
  provide native-script topic guides in both interfaces.
- Measured clean release outputs below. Each APK passed `zipalign -c -P 16 4`. The signed
  v1 manifest and signature in all five outputs matched the test resources byte for byte.
  `bundletool` 1.18.3 validated the AAB and confirmed `cc.esdy.ark` 3.0 (3000), SDK
  26 minimum / 36 target and disabled language splitting. Camera, GPS and Wi-Fi are
  optional features. These sizes exclude release signatures.

| Output | Code | Unsigned bytes |
|---|---:|---:|
| Universal APK | 3000 | 206,203,765 |
| armeabi-v7a APK | 3001 | 68,643,645 |
| arm64-v8a APK | 3002 | 76,047,629 |
| x86_64 APK | 3003 | 74,934,247 |
| Play bundle | 3000 | 68,591,357 |

On an offline Android 16 emulator, installed a copy of the shrunk x86_64 release
APK signed with a disposable test key. The torrent catalogue showed 483 choices.
Imported and verified Python from the partial signed folder. **Ask Ark** opened the
`asyncio` citation in the ZIM reader. English read-aloud showed the current passage,
paused, changed from 1× to 0.75×, resumed and stopped.

### Upgrade and offline reading

- Installed 3.0 over a 2.4 debug installation on Android 16. Dark theme, the paused Food
  and growing download, Python Tutorial history and page 3 of *Where There Is No Doctor*,
  chapter 2 survived. The PDF still matched the signed hash. **Offline check** listed
  one paused download. **Run full check** verified the two saved books and recorded the
  check time without resuming the download.
- With no default network and both signed fixtures, all 20 instrumentation checks
  passed without skips on Android 16 and 14. They covered native torrent and search,
  storage grants, verification and damage detection, reading and study data, HTTP
  reading, interrupted import, duplicate skipping, readiness and
  [cited search](ASK-ARK.md). English speech completed
  on Android 16. On the final run Android 14 reported no English voice, and neither
  emulator had an offline Hindi voice. The reader declined playback in each missing case.
- In the Hindi interface, the catalogue counted 482 English books and chapters, one
  untagged map and zero Gujarati books. The Gujarati **પાણી** shortcut found the English
  *Water Treatment Library* without queuing a download.
- **Ask Ark** found `local traditions` and opened chapter 1 on PDF page 2. Created a card
  from that bookmark, reviewed it and answered a quiz correctly with different letter case.
  The Hindi study screen retained the next day's review and 1/1 score.
- Exported a 912-byte reading backup through Android Files on Android 16. On Android 14
  a truncated 90-byte copy was rejected before preview. Merged the original via Files
  and restarted Ark. The Python Tutorial history, two PDF positions, bookmark, study
  card, next review and quiz score survived. The card reopened chapter 1 at page 2
  with the bookmark present. The three saved files still matched the signed hashes.
- Using Android Files with a partial signed v1 folder, **Reuse an Ark edition** adopted
  the existing Python ZIM on Android 16 and copied chapter 1 on Android 14. Each reported
  one checked item. Comparisons between *different* signed editions used generated test
  fixtures, as described in [Edition upgrades](EDITION-UPGRADES.md).

### Nearby library

- On emulator Wi-Fi, Android 16 offered the Python ZIM (4,775,641 signed bytes). Android
  14 accepted it, then offered chapter 1 (452,195 signed bytes) in a separate session.
  Android 16 reviewed and accepted the return offer. Both devices recorded both books as
  verified and each file's SHA-256 matched the manifest.
- Decoded the pairing, browser and APK QR codes from screenshots using ZXing. Tested
  camera and Nearby devices explanations, denial and manual pairing. Concurrent HTTP
  clients opened the shelf, searched and read a ZIM article. The sender showed two recent
  visitors. The optional APK download matched the installed debug APK in that run
  (150,755,610 bytes). Adding ZXing Core alone to otherwise identical 2.4 debug builds
  changed the APK from 149,082,164 to 149,377,076 bytes (+294,912); this does not measure
  its contribution after release shrinking.
- Pressing Home immediately after **Copy to this phone** could abandon the handoff while
  the activity waited for a worker. After moving the handoff to confirmation, tested
  against a local HTTP fixture on Android 14. Pressed Home, confirmed the service was
  running and force-stopped the app after 196,608 of 289,242 bytes reached disk. The
  chapter was not marked verified. After fresh pairing the preview showed 92,634 bytes
  remaining. Pressed Home again. The client requested `bytes=196608-`, checked chapter 2
  against the signed hash and removed the stage. Android logged no dropped notifications
  during this run with throttled progress updates.
- On Android 16, **Offline check** reported a 64,000-byte staged fixture. **Manage library
  storage → Remove interrupted copies** removed it after confirmation. The two checked
  books, an unverified chapter and the paused download were preserved.

### Map and experiments

- Used a 53,513,084-byte local Delhi fixture with three synthetic places on Android 14.
  After denying GPS, manual browsing, saving and revisiting a pin, nearby hospital,
  station and town results, and a 1.1 km straight-line measurement worked offline. With
  permission, the emulator returned one fix outside India. Ark displayed its age and
  accuracy, identified it as outside coverage and released the GPS listener. An injected
  Delhi fix centred the map on the test coordinates with the specified ±8 m accuracy.
  The previous pin was still present after the reading backup merge.
- [Ask Ark](ASK-ARK.md) returned the expected first citation for 12/14 answerable host
  fixtures and abstained on 6/6 unsupported questions. The [mesh lab](MESH-LAB.md) passed
  eight host tests. Its delivery and range assumptions are simulated; it adds no transport
  to Android.

Physical checks still outstanding: hotspot creation and joining, camera scanning in real
lighting, GPS reception, Hindi speech with an installed voice, removable storage, battery
and sustained throughput. Android 8–12 hardware and fluent-reader review of the regional
guides were not available for this run.

## Android 3.0 signed release checks (15 Dec 2026)

- All four signed APKs passed `apksigner` verification (v2 and v3) with the published
  certificate. With Python 3.12 and `apksigcopier` 1.1.1, applying the signature from
  each APK to the corresponding unsigned project build reproduced it byte for byte.
  This was not a separate F-Droid rebuild. Native libraries in all four signed APKs
  were uncompressed and 16 KiB aligned. The signed universal APK measured 206,230,734
  bytes (206 MB rounded).
- The signed Play bundle measured 68,612,303 bytes. Its JAR signature verified with
  the same certificate. All 203 original entries matched the unsigned bundle; only
  `META-INF/MANIFEST.MF`, `META-INF/ARK.SF` and `META-INF/ARK.RSA` were added.
  `bundletool` 1.18.3 and the upload dry run confirmed `cc.esdy.ark` 3.0 (3000),
  minSdk 26, targetSdk 36, no language splits and 431 characters of release notes.
  The signed x86_64 APK and bundle requested the same 13 permissions. All six hardware
  features were optional.
- On a fresh Android 16 x86_64 emulator in airplane mode, installed the published
  2.4 APK (2403), selected dark mode and paused Food and growing. After a restart,
  installed the signed 3.0 APK (3003) over it. The app UID, first install time, dark
  theme and **Paused by you** state were preserved. The 2.4 APK matched the public
  release asset's SHA-256. The earlier debug upgrade covered existing books and
  reading positions; this release-key upgrade started with a paused download.
- After that update, **Reuse an Ark edition** imported the Python ZIM and chapter 1
  of *Where There Is No Doctor* from a partial signed folder (5,396,037 bytes including
  both manifest files). After restarting offline, **Ask Ark** opened `asyncio` in the
  ZIM reader and `local traditions` at page 2 of 16 in the PDF. **Run full check**
  verified both items. The queue still showed one paused download and no failures.
- Moved both books to an Android virtual SD card. The event log recorded the start
  and stop of `LibraryMoveService`. **Continue reading** reopened `asyncio` from
  the card. After advancing to PDF page 3 and leaving the reader with Back, the page
  survived an app restart and a move back to phone storage. Full checks passed on
  both volumes and Food and growing stayed paused. This did not test a physical card.

## Android Quick Find development build (15 Dec 2026)

- Built the debug app and instrumentation APK with the normal and an isolated debug
  application ID. All 299 JVM tests passed, with no lint errors. The offline run on
  Android 16 x86_64 returned `INSTRUMENTATION_CODE: -1`. Its new Quick Find check
  found the saved Python book and its articles together, and limited `doctor` to the
  one saved PDF chapter. It used the same two signed v1 fixtures as the Ask Ark checks.
- On an empty library, `python` opened the prefilled offline catalogue. With the Python
  ZIM saved, it found the book and eight articles. Opened **General Python FAQ**, changed
  reading size and used in-archive search to open **Developing with asyncio**. Opening
  Tools over a scrolled article and tapping outside returned an identical screenshot.
- **Ask Ark** opened the `asyncio` article. With both books saved, **Search one book**
  scoped `local traditions` to *Where There Is No Doctor*, chapter 1. The citation
  opened page 2 of 16. Advanced to page 3, closed Tools, returned to Search and opened
  the same book by title; it resumed on page 3. Only the ordinary search was present
  in recent-search preferences. Clear and Undo worked.
- Checked light and dark mode, Hindi controls, landscape and a 320 dp-wide layout
  with font scale 1.4. Checked the readiness dashboard, Study, Nearby, bookmarks,
  backup and the drive picker. An unsaved map opened the download review. Resumed
  and paused Food and growing in airplane mode; it stayed paused after restart.
  Removing the test PDF changed the Tools banner from **Ready offline** with two
  books to **Check library** with one missing file. These were emulator checks.

### Quick Find review and fixes (15–16 Dec 2026)

Three independent reviews covered Search and Ask Ark, reader navigation, and the
library and downloads. Tested the fixes offline with an isolated debug app on an
Android 16 x86_64 emulator and the same signed Python ZIM and Doctor PDF fixtures.
All 302 JVM tests passed. Debug lint reported 0 errors and 32 warnings. The device
runner returned `INSTRUMENTATION_CODE: -1`.

- The device runner removed and restored the ZIM, then moved the temporary library
  to emulated external storage and back. An article found before the move resolved
  to the new file and the original entry. This did not test a physical SD card.
  During a reserved recheck, **Resume** and **Resume all** kept the queue paused.
- On screen, `python` reported one book and eight articles in one archive. Checked
  the English and Hindi labels. `???` returned no matches. JVM checks covered
  metadata-only title matches, C++ and Hindi digits. Back and Clear input both
  reset a one-book Ask scope; removing the scoped PDF cleared its citations.
  The open Tools drawer updated after file removal and restoration over both
  Search and a reader.
- Clear and Undo preserved an unsent draft across a theme change. With large text,
  the catalogue link at the end of search results stayed visible after changing
  theme and after returning from an article with Android set to destroy stopped
  activities. Keyboard focus followed the mode switch and bottom tabs.
- An edited study answer survived cancelling Nearby, switching tabs and opening a
  download notification. The waiting notification opened Downloads both with Ark
  running and after its process was killed. While sharing, a refused drive import
  preserved the open reader and catalogue selection. Repeated PDF and ZIM bookmark
  jumps left one reader in Android's activity stack; cancelling kept its place.
- At 320 dp landscape height and 1.45 font scale, the **Developing with asyncio**
  result was 54 dp high after rotation. In a 320 × 335 dp window at 1.4 font scale, paused
  speech left 72 dp of the PDF visible. Resizing and stopping kept page 2 selected.

## Android 3.1 signed release checks (16 Dec 2026)

- Built the four APKs and the Play bundle in a clean workspace. All 302 JVM tests
  passed. Debug and release lint each reported 0 errors and 29 warnings.
- `apksigner` verified v2 and v3 signatures with the published certificate for all
  four APKs (3100–3103). With Python 3.12 and `apksigcopier` 1.1.1, copying each
  signature to the matching unsigned build reproduced the signed APK byte for byte.
  Native libraries were uncompressed and aligned to 16 KiB. The signed universal
  APK measured 206,239,038 bytes (206 MB rounded).
- The signed Play bundle measured 68,638,480 bytes. Its JAR signature verified with
  the same certificate. All 205 original entries matched; only the three signature
  files were added. `bundletool` 1.18.3 and the upload dry run verified `cc.esdy.ark`
  3.1 (3100), minSdk 26, targetSdk 36, no language splits and 425 characters of
  release notes. The APKs and bundle requested the same 13 permissions as 3.0.
  All six hardware features were optional.
- On a fresh Android 16 x86_64 emulator in airplane mode, installed 3.0 (3003)
  matching the GitHub asset's SHA-256. Imported the signed Python ZIM and chapter 1
  of *Where There Is No Doctor*, bookmarked `asyncio` and PDF page 3, selected
  dark mode and paused Food and growing. Restarted the emulator, checked the
  saved state and installed the signed 3.1 APK (3103) over 3.0. The app ID and
  first install time were unchanged. Quick Find opened in dark mode with both books.
- **Continue reading** reopened `asyncio`. Both bookmarks appeared under **Tools →
  Bookmarks & notes**. Searching for `doctor` and opening the title resumed the PDF
  on page 3 with its bookmark. `python` returned the book and eight articles in
  one archive. Opened **General Python FAQ** and returned to the results.
- **Ask Ark** found `local traditions` and opened page 2 of 16. After a cold restart,
  recent searches showed `python` and `doctor`, without the question. Clear and Undo
  worked. Switched to light mode and opened the page 3 bookmark from Tools.
  **Run full check** verified both books. Offline readiness showed one paused
  download and no failures after restarting.

## Android size and reliability audit (16 Dec 2026, development build)

### Package measurements

Rebuilt the unsigned 3.1 baseline and matched all five archived SHA-256 digests.
The development build used JDK 21, SDK 36, Build Tools 36.0.0 and NDK r28c
(`28.2.13676358`) on Linux. Two clean offline builds, the second with
`--no-build-cache`, produced byte-identical unsigned APKs and bundle.

| Output | 3.1 bytes | Development bytes | Reduction |
|---|---:|---:|---:|
| ARM64 APK | 76,055,281 | 32,613,563 | 57.1% |
| ARMv7 APK | 68,651,297 | 28,788,439 | 58.1% |
| x86_64 APK | 74,941,903 | 33,648,879 | 55.1% |
| Universal APK | 206,211,417 | 82,670,409 | 59.9% |
| App bundle | 68,617,318 | 65,978,582 | 3.8% |

- `bundletool` 1.18.3 **estimated** a full download of 15,703,398 bytes, down
  from 27,023,642 bytes, for Android 16, ARM64 with ARMv7 support, 420 dpi and
  `en-IN`. The corresponding test-signed APK splits **measured** 33,923,719
  bytes. These figures exclude books, caches and Android's compiled code.
- The bundle includes 30,714,027 compressed bytes of diagnostic symbol metadata
  that do not ship in the device splits. Validated the bundle and checked all
  four APKs with `zipalign -c -P 16 4`. The torrent decompressed to the original
  bytes; the signed manifest and signature matched in each archive.
- Checked all 12 stripped ELF files and the ZIM wrapper dependencies. The
  [package checks](../android/README.md#release-packages) rejected a one-byte
  change to ARM64 `libzim.so` in both APK and bundle, and rejected an APK padded
  past the 9,000,000-byte non-native budget.

### Offline checks

All 385 JVM tests passed, none skipped. Debug and release lint each reported
0 errors and 33 warnings. The [device suite](../android/README.md#offline-emulator-checks)
passed 36 checks in English and 36 in Hindi, none skipped, on a disposable
Android 16 x86_64 emulator in airplane mode.

- Rechecked signed books with missing and invalid local metadata, detected
  same-length corruption and kept healthy books available in an incomplete
  subject. A stale upgrade cancellation was refused. A completed Python archive
  became readable while an unrelated file was stalled. Verified stage cleanup,
  the last paused selection, network policy changes and foreground timeout.
- With the engine blocked on storage, launch and Back completed in 1,478 ms
  (English) and 1,562 ms (Hindi). Scanning 444 sparse Health paths took 102 and
  163 ms. The next live progress snapshot reused the inventory. In the English
  run, consecutive upload-only sessions increased process `rchar` by 4,944,002
  and 1,065,086 bytes. These are process read counts, not physical disk traffic.
- Exercised offline article search, interrupted phone copies, browser sharing,
  PDF text and outlines, reader removal, a move to emulated external storage
  and back, and loss of both WebView renderers. The hidden About panel in the
  signed Water Treatment archive did not appear in Ask Ark citations. Grouped
  subject descriptions exposed pause, failure and live percentage in both languages.
- In Android WebView, replacing Delhi with Mumbai and immediately pressing
  Enter no longer selected Delhi. Launch through the second result took 924 ms
  in English and 1,099 ms in Hindi. This used a 557,822-row, 26,627,395-byte
  **proxy** with a different digest from the signed index and a stub map.
- On R8 x86_64 splits signed with a test key, checked notification navigation,
  process recreation during drive selection, reuse of two signed books from a
  partial pack, ZIM article search and rotation, PDF zoom and page text, and
  backup merge and replacement through the document picker. A retained article
  adopted dark mode. After installing the final splits over the test build,
  both books remained and `list` returned eight articles including **List Objects**.
- JVM fault tests covered interrupted restore writes and cleanup, stale personal
  edits, multipart backup limits, drive and web copy failures, and simulated
  card removal and replacement. Two bad files stopped a drive import without
  losing the earlier verified book or its count in the summary.

The signed upgrade and ARM64 translation checks follow below.

## Android 3.1.1 signed release checks (16 Dec 2026)

Two clean offline builds with JDK 21, SDK 36, Build Tools 36.0.0 and NDK r28c
produced byte-identical unsigned APKs and bundle. Both builds disabled the
Gradle build cache; the second also disabled the configuration cache. All
385 JVM tests passed, none skipped. Debug and release lint each reported
0 errors and 33 warnings.

| Installer | Version code | Signed bytes measured |
|---|---:|---:|
| Universal | 3110 | 82,699,134 |
| ARMv7 | 3111 | 28,815,672 |
| ARM64 | 3112 | 32,641,328 |
| x86_64 | 3113 | 33,677,604 |

- `apksigner` verified v2 and v3 signatures with the published certificate.
  `apksigcopier` 1.1.1 on Python 3.12 reproduced each signed APK byte for byte
  from its unsigned build and extracted signature. All four passed 16 KiB
  alignment checks. The native libraries matched the pinned hashes, and the
  torrent, signed manifest and signature matched the source files.
- The signed Play bundle measured 66,000,247 bytes. Its JAR signature matched
  the release certificate. All 211 original entries matched, with just three
  signature files added. `bundletool` 1.18.3 validated the bundle and confirmed
  identical manifest and configuration before and after signing. The upload
  dry run verified `cc.esdy.ark` (3110) and 356 characters of release notes.
  The app retains the same 13 permissions as 3.1, six optional hardware
  features and both languages without language splits.
- **Offline upgrade, Android 16 x86_64 (3103 → 3113).** Installed the published
  3.1 APK, imported Python Docs and chapter 1 of *Where There Is No Doctor*
  from a partial pack and rebooted the emulator before updating. The app ID
  and first install time stayed the same. Dark mode, recent searches, both
  bookmarks, PDF page 3, **Continue reading** on `asyncio` and a paused
  Food and growing download survived. `python` found the saved book and eight
  articles. Opened **General Python FAQ** and zoomed the PDF. Ask Ark opened
  `local traditions` on page 2 without adding the question to recent searches.
  The full check verified both books. After a cold restart the queue still
  showed one paused download and no failures.
- **ARM64 APKs under translation (3102 → 3112).** On a fresh app installation
  on the same offline emulator, Android's `libndk_translation.so` ran the
  ARM64 builds. As with x86_64, the 3.1 APK matched its published SHA-256.
  The upgrade retained the app ID, first install time, two books, FAQ
  bookmark, recent search and paused download. Search returned eight articles,
  the bookmarked article and PDF opened, and both books passed a full check.
  Resuming the queue waited for unmetered Wi-Fi, then pausing worked again.

Still unverified: physical ARM64 and ARMv7 devices, older supported Android
versions, real removable storage, profiling the signed map index on Android
and reproduction through the F-Droid recipe.
