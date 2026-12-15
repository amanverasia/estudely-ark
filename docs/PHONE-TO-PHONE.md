# Phone-to-phone sharing and a local library server

**Status: implemented and shipped.** Sharing has been in the Android app since 2.2, with fixes in 2.2.1.
This document describes the shipped code in the 2.3.1 tree; it started as a design draft and is no longer a
proposal. Release notes and test evidence:
[`PROTOTYPE-RESULTS.md`](PROTOTYPE-RESULTS.md#phone-to-phone-sharing-and-local-library-server-8-dec-2026),
[`PROTOTYPE-RESULTS.md`](PROTOTYPE-RESULTS.md#two-emulator-phone-to-phone-copy-and-22-release-fixes-8-dec-2026)
and [`PROTOTYPE-RESULTS.md`](PROTOTYPE-RESULTS.md#221-import-and-offline-sharing-fixes-8-dec-2026).

Scope: the Android app (`cc.esdy.ark`) copies subjects from another phone on the same Wi-Fi or hotspot,
and serves its library to other devices while sharing runs. The receiver reuses the verified import
pipeline in [`IMPORT-FROM-STORAGE.md`](IMPORT-FROM-STORAGE.md).

## 1. What it does

Two phones on the same network, no internet: the sending phone starts **Share with another phone**, the
receiving phone picks it under **Copy from another phone**, enters the 6-character code, and copies the
subjects with the same verification as a USB import (signature pinned to the app, exact pack match, per-file
SHA-256, read-back, atomic rename). The sender's server also has a plain HTML index of the shared files at the session URL, so a browser on the same network can download them while sharing runs (the app does not display that URL; see section 10).

Non-goals, still true: no Wi-Fi Direct / Bluetooth transport; no ZIM browsing for the browser (only file
downloads; Kiwix serves ZIM content on the desktop pack); no cloud rendezvous; no sending anything but pack
files and the signed manifest; no internet requirement; no accounts. The QR-code and local-only-hotspot
flow, including APK sharing for phones without the app, is enhancement issue #20 and is **not built**.

## 2. How the user triggers it

**Sender: Settings → Share with another phone** (`LibraryTransfers.showShareSheet`).
- Requires `engine.importAllowed()` and at least one saved (READY) subject.
- The sheet lists saved subjects with checkboxes; the last selection is remembered (`SHARE_DRAFT`). There
  is no Select all button.
- **Start sharing** starts `PackServerService` with a fresh 6-character code (`PackServer.newCode()`), then
  the status sheet opens 800 ms later.

**Sender status** (`showSharingStatus`): the code and every reachable address with its kind, e.g.
`Address: 10.0.2.15:8080 (Wi-Fi)` or `or 172.16.0.5:8080 (this phone's hotspot)`, plus "Anyone on this Wi-Fi
with the code can copy the shared subjects." The address list refreshes while the sheet is open. **Stop
sharing** ends the server; **Close** only hides the sheet. The notification shows "Sharing at
http://…" (or asks the user to connect to Wi-Fi) with a Stop action.

**Receiver: Settings → Copy from another phone** (`LibraryTransfers.showReceiveSheet`).
- Disabled while this phone is sharing or importing, or while its storage is unavailable or moving.
- NSD discovery runs for 3.5 s. Found phones are listed by service name, with **Enter address instead**;
  if none is found the dialog says "No sharing phone was found. Enter its address instead."
- Picking a phone resolves it; **Enter address** accepts `host:port` (an `http://` prefix or a path is
  stripped). Then the 6-character code is entered (upper-cased).
- `connectAndInspect` POSTs the code to `/pair`, gets the session token, reads and verifies the other
  phone's manifest with the built-in key, checks compatibility, plans, and shows the same subject sheet as
  a drive import. Import then runs through `ImportService.startHttp` and `HttpPackSource`.

**Browser (laptop):** the server serves an HTML index at `/s/<token>/` with download links grouped by
subject plus `MANIFEST.tsv`. The root `/` answers 403. The token is not shown in the app's UI, so this page
is not reachable from the phone's screen alone (see section 10).

## 3. Architecture as shipped

| Unit | Kind | Responsibility |
|---|---|---|
| [`HttpPackSource`](../android/app/src/main/java/cc/esdy/ark/HttpPackSource.java) | pure Java, JVM-tested | `PackImport.Source` over HTTP: `GET` for streams, sizes and existence from the server's `list` (loaded once, failure cached); 10 s connect and 30 s read timeouts; no redirects |
| [`PackServer`](../android/app/src/main/java/cc/esdy/ark/PackServer.java) | pure Java, JVM-tested | Read-only HTTP server: pairing and token, allowlist of shared files, manifest and signature, `list`, HTML index, files with HEAD and Range; 4 workers, 5 s socket read timeout, 8 KiB lines, 64 headers, 5 pairing attempts |
| [`PackServerService`](../android/app/src/main/java/cc/esdy/ark/PackServerService.java) | foreground service (`dataSync`) | Starts the server on an available port, registers NSD, picks local addresses, stops after 10 idle minutes, notification with Stop |
| [`NsdDiscovery`](../android/app/src/main/java/cc/esdy/ark/NsdDiscovery.java) | Android | Registers/discover/resolves `_ark._tcp` with the framework `NsdManager`; discovery lists names only, one resolve at a time |
| [`LocalAddress`](../android/app/src/main/java/cc/esdy/ark/LocalAddress.java) | pure Java, JVM-tested | Chooses reachable IPv4 addresses, best first: Wi-Fi, Ethernet, this phone's hotspot, USB/Bluetooth tethering, other local network; never mobile data or VPN; interface classification |
| [`LibraryTransfers`](../android/app/src/main/java/cc/esdy/ark/LibraryTransfers.java) | changed | Sender and receiver sheets, code entry, `/pair` request, wiring to `ImportService` |
| [`ImportService`](../android/app/src/main/java/cc/esdy/ark/ImportService.java) | changed | `startHttp(base, ids)`: the same re-verify, plan and copy pipeline as a drive import |
| [`PackImport`](../android/app/src/main/java/cc/esdy/ark/PackImport.java) | unchanged | The copy pipeline is transport-agnostic through `Source` |

Data flow: sender sheet → `PackServerService` (server + NSD) ⇄ receiver `NsdDiscovery` → `/pair` →
`/s/<token>/` base → `PackImport.readAndVerify` (pinned key) → `checkCompatible(engine.torrentIndex())` →
plan → sheet → `ImportService` → `HttpPackSource` per file → summary.

## 4. Protocol (HTTP/1.1 on the LAN, as shipped)

All paths are under `/s/<token>/` except the pair handshake. The token is 16 random bytes in hex, kept in
memory. The 6-character code uses the Crockford base32 alphabet (`0123456789ABCDEFGHJKMNPQRSTVWXYZ`, no
I, L, O or U). Only GET and HEAD are served, plus `POST /pair`; other methods get 405. Request paths are
percent-decoded, then looked up in an in-memory allowlist, never joined to a filesystem path.

| Request | Answer |
|---|---|
| `GET /` or any path without the token | `403` "Use the full address shown on the sharing phone." |
| `POST /pair` with the code (at most 64 body bytes) | `200 <token>`, or `403` "Wrong code"; after 5 wrong codes `403` "Too many wrong codes. Sharing stopped." and the server closes |
| `GET /s/<token>/` | HTML index of the shared files (grouped by subject) and `MANIFEST.tsv` |
| `GET /s/<token>/MANIFEST.tsv` / `.sig` | The exact signed bytes and signature |
| `GET /s/<token>/list` | `path<TAB>size` lines for every shared file |
| `HEAD /s/<token>/<path>` | `200` with `Content-Length`, or `404` |
| `GET /s/<token>/<path>` | The file, `Accept-Ranges: bytes`; a `Range` header gives `206` with `Content-Range` (single range or suffix), `416` if invalid |

Responses are streamed from disk with a 64 KiB buffer, one request per connection (`Connection: close`), a
5 s socket read timeout, and 4 workers with a limit of 12 connections including queued requests. Range applies to subject
files; the manifest, signature, list and index are returned whole. Files are opened read-only. Only files
belonging to the chosen verified subjects, and existing on disk, are in the allowlist.

The manifest is verified by the receiver with `SshSig.releaseKey()`, so a malicious server cannot inject
files: the copy pipeline rejects paths and hashes it does not know. The transport itself is cleartext HTTP
(the network security config permits it); the signature and per-file SHA-256 provide authenticity, not the
network.

## 5. Security and privacy

- **Trust:** exactly the app's built-in key, like every other import. The server is untrusted; the pairing
  code only gates access to the files, not their content (which is signed).
- **Exposure:** while sharing runs, `PackServer` listens on all interfaces on an available port. File
  access still requires the session token, which is only obtained by pairing with the code. The UI shows
  only addresses chosen by `LocalAddress` (mobile data and VPN are filtered out). No UPnP, no
  internet-forwarding. The service stops on Stop or after 10 idle minutes.
- **Confidentiality** is not promised on a shared network: anyone who can reach the port and knows the
  6-character code can pair and download the shared subjects. There is no encryption and no per-receiver
  identity.
- **DoS limits:** request/header lines ≤ 8 KiB, at most 64 headers, 4 workers, 5 pairing attempts, an
  allowlist for every path, and 404 for anything unshared.
- **Logging:** `PackServer` logs no tokens, codes or paths (only exception messages on failures). Import
  logs may name pack-relative paths.
- **NSD:** advertises `Estudely Ark (<device model>)` and the port on `_ark._tcp`. No TXT data, and the code
  is not broadcast.

## 6. Battery and lifecycle

- The sender's server is a foreground service (`dataSync`) with a notification (Stop action), like
  `ImportService`. Notification permission is requested before starting on Android 13+.
- It runs on battery; there is no "while charging" condition and no checkbox.
- There is no Wi-Fi-only check and no network monitoring: if Wi-Fi drops, the service keeps running (the
  address list may be empty) until Stop or the idle timeout.
- Idle stop: 10 minutes without a request, checked every 30 s.
- The receiver's copy is the existing `ImportService`, so the same foreground rules and `onTimeout`
  handling apply.

## 7. Failure and recovery

| Event | Behaviour |
|---|---|
| No sharer at the address / wrong port | The connect dialog reports the HTTP or connection error ("Could not copy from that phone") |
| Wrong code | The error dialog shows "Wrong code"; after 5 wrong codes the server closes |
| Sender stops or network drops mid-file | The current `.part` is deleted; finished subjects stay imported; retrying reuses complete files |
| Space runs out | Preflight when Import is pressed; if it still runs out, that subject fails and earlier ones stay |
| Different pack version | Refused with the same wording as a drive import |
| Sender has the subject but it is not verified | Not offered at all (`sharedFiles` uses `verified()`) |
| Two receivers at once | Both can copy (4 workers); there is no connection counter |
| App killed on the sender | The service dies; the receiver sees EOF and that subject fails; finished subjects stay |
| No signed manifest in the sender's library | Sharing does not start; the sheet says sharing stopped |
| No available listening port | Sharing does not start; the sheet says sharing stopped |

No journal: identical reasoning to the drive import. The receiver never deletes anything on the sender, and
every destination file is absent, a discardable `.part`, or fully hashed at its final name.

## 8. Tests and verification

All Android tests are JVM unit tests in
[`android/app/src/test/java/cc/esdy/ark`](../android/app/src/test/java/cc/esdy/ark); there is no
`android/app/src/androidTest` in the tree.

| Test | Covers |
|---|---|
| [`PackServerTest`](../android/app/src/test/java/cc/esdy/ark/PackServerTest.java) | Pairing and shutdown, idle and active connections, allowlist and encoded paths, exact file and metadata bytes, index links, HEAD, single and suffix ranges, invalid ranges and whole-only metadata |
| [`HttpPackSourceTest`](../android/app/src/test/java/cc/esdy/ark/HttpPackSourceTest.java) (7) | Sizes and streams; double close; missing file; sizes from one `list` request; base URL without trailing slash; wrong token and unreachable server fail cleanly |
| [`LocalAddressTest`](../android/app/src/test/java/cc/esdy/ark/LocalAddressTest.java) (7) | Wi-Fi preferred over mobile data; VPN never offered; hotspot after Wi-Fi and alone when no Wi-Fi; loopback/link-local/duplicates dropped; only Wi-Fi and Ethernet may use non-private ranges; interface classification; IPv4 checks |
| [`PackImportCopyTest`](../android/app/src/test/java/cc/esdy/ark/PackImportCopyTest.java) | Includes "an imported pack can be served immediately by `PackServer`" |

Emulator evidence in [`PROTOTYPE-RESULTS.md`](PROTOTYPE-RESULTS.md#two-emulator-phone-to-phone-copy-and-22-release-fixes-8-dec-2026):
two emulators, a real signed manifest, a 111 MB subject copied end to end with every file matching its SHA-256
and no `.part` leftovers; the cleartext-HTTP and per-file HEAD bugs found there are fixed. The protocol was
also checked with curl/adb forward earlier: 403s, pairing, `list`, HEAD, a 100-byte Range and a full
byte-identical download. CI (`.github/workflows/android-test.yml`) runs `./gradlew testDebugUnitTest
lintDebug`.

## 9. Design decisions (8 Dec 2026)

1. **Transport:** HTTP over the existing Wi-Fi/hotspot.
2. **Pairing:** 6-character code.
3. **Share scope:** chosen subjects, remembering the last selection.
4. **Battery:** sharing may run on battery.
5. **Laptop access:** the plain download index.
6. **BitTorrent mode:** none; seeding stays a separate setting.
7. **Resume:** restart the current file; completed files and subjects are kept.
8. **Receivers:** keep serving until Stop or 10 idle minutes.

## 10. Not built yet / where the shipped code differs

Not built, clearly marked:
- **QR code, local-only hotspot, camera scanning and APK sharing (issue #20).** The app does not start a
  hotspot and shows no QR code. It does detect and show the address of a hotspot the user turned on, and it
  keeps manual address entry and NSD discovery.
- **NSD TXT record with a code hash.** The advertisement carries only the service name and port.
- **Connection counter** ("N devices connected") in the sender sheet.
- **Select all** in the share sheet.
- **Battery/charging option** for sharing.
- **Wi-Fi-only binding and network-drop auto-stop.** The server binds all interfaces and keeps running
  until Stop or the idle timeout.
- **Laptop index exposure.** The page exists at `/s/<token>/`, but the app shows only `host:port` and the
  code, never the token, so a browser cannot reach it from what the phone displays.
- **Receiver-side resume.** The server supports Range, but `HttpPackSource` issues plain GETs, so a failed
  file restarts.
- **TLS.** The transport is cleartext by design; content is verified by signature and hash.
- **APK download page** for phones without the app (part of #20).

Shipped but different from the draft: the code is generated by
`PackServer.newCode()`; the sender lists only READY subjects and remembers the last selection; the
receiver's discovery window is 3.5 s; pairing is a plain POST of the code, with the token in the URL.
