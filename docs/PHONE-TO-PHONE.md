# Phone-to-phone sharing and a local library server

Design draft, 8 Dec 2026, branch `next/android-features`. Status: proposal; no code exists yet.
Scope: the Android app (`cc.esdy.ark`) copies subjects from another phone on the same Wi-Fi or hotspot, and can
serve its library to other devices (phone or laptop browser) while it runs.

## 1. Summary and non-goals

Two phones on the same network, no internet: the sending phone starts **Share from this phone**, the receiving
phone picks it up under **Copy from another phone**, and the subjects are copied with the same verification as a
USB import (signature pinned to the app, exact pack match, per-file SHA-256, read-back, atomic rename). The
sender also serves a plain index page so a laptop can download files from the library while it is shared.

Non-goals: no Wi-Fi Direct / Bluetooth transport in v1 (needs a network in between); no ZIM browsing for the
browser (only file downloads; Kiwix serves ZIM content on the desktop pack); no cloud rendezvous; no sending
anything but pack files and the signed manifest; no internet requirement; no accounts.

## 2. Why this is small

Most of the flow already exists:

- `ImportService` + `PackImport` already do the risky part (verify, plan, copy, hash, read-back, rename,
  mark imported in one durable commit). A new `HttpPackSource implements PackImport.Source` is the only new
  transfer code; everything after `open(rel)` is unchanged.
- `LibraryEngine.torrentIndex()` already gives the exact expected file list for compatibility checks.
- Android's `NsdManager` (framework, no dependency) can advertise and discover `_ark._tcp` services.
- BitTorrent seeding already works (`SeedJob`), so the fallback path needs nothing new.

## 3. User flow

**Sender: Library settings → Share from this phone.**
- A sheet lists the saved subjects (checkboxes; "Select all"). Start sharing opens a foreground service that
  serves only the chosen subjects' verified files plus `MANIFEST.tsv` and `MANIFEST.tsv.sig`.
- The sheet shows: the network address (`http://192.168.1.5:8080`), a 6-character code, and "2 devices connected".
  Stop sharing ends the server. Sharing stops by itself after 10 minutes with no receiver.
- If the phone is a hotspot, its address is the gateway address; discovery may not cross a hotspot, so the
  address and code are always shown to type in.

**Receiver: Library settings → Copy from another phone.**
- A list of nearby sharers (discovered by NSD) with the sender's device name; or **Enter address** for the
  hotspot/manual case. Then a 6-character code field.
- After pairing, the sender's verified manifest is listed with the same subject sheet as USB import (new,
  partly on this phone, already saved, sizes, space footer). Import runs through `ImportService`.

**Laptop:** open `http://192.168.1.5:8080/` while sharing; a plain page lists the shared subjects and files as
download links (with sizes). No login beyond the same session URL shown on the phone.

## 4. Architecture

| Unit | Kind | Responsibility |
|---|---|---|
| `HttpPackSource` | new, plain Java (JDK `HttpURLConnection` or `Socket`), unit-tested | `PackImport.Source` over HTTP: `open/size/exists`, HEAD or ranged GET, timeouts, cancellation |
| `PackServer` | new, plain Java, unit-tested | Serves the manifest, a file list page and files from a root folder; token check; bounded requests |
| `PackServerService` | new FGS (`dataSync`) | Owns `PackServer` + `NsdManager` registration; notification with Stop; stops on idle or when the last receiver leaves |
| `NsdDiscovery` | new, Android | Registers `_ark._tcp` with the code hash in TXT; resolves peers for the receiver list |
| `ShareSheet` in `MainActivity` | changed | Sender subject choice, address/code display; receiver list, code entry, then the existing import sheet |
| `ImportService` | changed | Accept an HTTP tree/source in addition to SAF (same plan/copy path, same locks) |
| `PackImport` | unchanged | The copy pipeline is transport-agnostic through `Source` |

Pairing: the sender picks a random 6-character code (Crockford base32, no ambiguous letters). The receiver
POSTs it once to `/pair`; the sender answers with a random 128-bit session token (in memory only) that the
receiver puts in every later URL. Five wrong codes stop the server. The code is shown on the sender's screen;
it is not broadcast in the NSD record (only a hash, so the receiver list can mark the right device).

Data flow: sender sheet → `PackServerService` (server + NSD) ⇄ receiver `NsdDiscovery` → `/pair` → `/manifest`
→ `PackImport.readAndVerify` (pinned key) → `checkCompatible(engine.torrentIndex())` → plan → `ImportService`
→ `HttpPackSource` per file → summary.

## 5. Protocol (v1, HTTP/1.1 on the LAN)

All paths are under `/s/<token>/` except the pair handshake. Only GET and HEAD; no directory traversal (paths
come from the verified manifest and are looked up in an in-memory map, never joined to a filesystem path from
the request).

| Request | Answer |
|---|---|
| `GET /` | 403; the index is at `/s/<token>/` (the full address shown on the phone) |
| `POST /pair` with the code | `200 <token>` or `403` (counted, 5 allowed; then the server stops) |
| `GET /s/<token>/MANIFEST.tsv` | the exact signed bytes |
| `GET /s/<token>/MANIFEST.tsv.sig` | the signature |
| `HEAD /s/<token>/<path>` | `200` with `Content-Length`, or `404` |
| `GET /s/<token>/<path>` | the file, `Accept-Ranges: bytes`, `Range` supported for resume |
| `GET /s/<token>/list` | `text/plain`: `path<TAB>size` lines (lets the receiver plan without downloading) |

Responses are streamed from disk with a 64 KiB buffer, one request per connection, 30 s idle timeout, and at
most 4 concurrent connections. Files are opened read-only. The server serves only files that are in the chosen
subjects, are `READY`, and exist on disk; anything else is 404.

The manifest is served before anything else and is verified by the receiver with `SshSig.releaseKey()`, so a
malicious server cannot inject files: the copy pipeline rejects paths and hashes it does not know.

## 6. Security and privacy

- **Trust**: exactly the app's built-in key, like every other import. The HTTP server is untrusted; the pairing
  code only gates access to the files, not their content (which is signed).
- **Exposure**: the server listens on the current Wi-Fi interface only, binds to the LAN address, answers only
  while the service runs, and stops after 10 idle minutes. No internet-forwarding, no UPnP.
- **Confidentiality** is not promised on a shared network: anyone with the token can download the pack. Say so
  in the sheet ("Anyone on this Wi-Fi with the code can copy these subjects").
- **DoS limits**: request line ≤ 8 KiB, header count/length bounded, 5 pairing attempts, no listing of anything
  outside the chosen subjects, 404 without saying whether a file exists elsewhere.
- **Logging**: never log tokens, codes, addresses or paths; log subject ids only.

## 7. Battery and lifecycle

- The sender's server is a foreground service with a notification (Stop action), like `ImportService`.
- It can run with the screen off, but the default suggestion is "while charging" (matching seeding); a checkbox
  allows it on battery.
- Wi-Fi only (`ConnectivityManager` check): if the network drops, the server keeps running for 30 s for
  reconnects, then stops with "Network changed".
- The receiver's copy is the existing `ImportService`, so the same foreground rules and timeout handling apply.

## 8. Failure and recovery

| Event | Behaviour |
|---|---|
| No pack at the address / not a sharer | "No Estudely Ark library at this address." |
| Wrong code | Shown inline; after 5 wrong codes the sender stops sharing |
| Sender stops or network drops mid-file | The current `.part` is deleted, finished subjects stay imported; retry reuses complete files |
| Space runs out | Preflight like USB import; copy fails that subject and keeps earlier ones |
| Different pack version | Refused with the same wording as USB import |
| Sender has the subject but not verified | It is not offered at all |
| Two receivers at once | Both copy; the sender's progress sheet counts connections |
| App killed on the sender | The service dies; the receiver sees EOF and reports a stopped import |

No journal: identical reasoning to USB import. The receiver never deletes anything on the sender, and every
destination file is either absent, a discardable `.part`, or fully hashed at its final name.

## 9. Test plan

**JVM**: `PackServerTest` (token auth, 404 for unshared/traversal paths, Range requests, HEAD, pair limits,
streaming a large file with a tiny buffer) using a real `ServerSocket` on loopback; `HttpPackSourceTest`
against that server (size/exists/open, missing file, server closed mid-read, cancellation); reuse the existing
`PackImport` copy tests with the HTTP source.

**Emulator (`ark-test`)**: two app instances on one emulator is not possible, so run the receiver against a
`PackServer` started from an instrumented/debug hook in the same process over loopback (10.0.2.2/127.0.0.1),
or two emulators on the build machine talking over the host network. Verify: discovery list, wrong code, pair,
subject sheet, import of a small fixture pack, cancel, sender stop.

**Manual on two devices** (moto g52 + Pixel/emulator): real Wi-Fi and hotspot, screen off, cancel at 30%,
unplug Wi-Fi at 70%, re-import; confirm hashes and that nothing on the sender changed.

## 10. Decisions (Aman, 8 Dec 2026)

1. **Transport:** HTTP over the existing Wi-Fi/hotspot.
2. **Pairing:** 6-character code.
3. **Share scope:** chosen subjects, remembering the last selection.
4. **Battery:** sharing may run on battery (checkbox).
5. **Laptop access:** yes, the plain download index.
6. **BitTorrent mode:** none; seeding stays a separate setting.
7. **Resume:** restart the current file; completed files and subjects are kept.
8. **Receivers:** keep serving until Stop or 10 idle minutes.

## 11. Estimated size

| File | Change | Lines (approx.) |
|---|---|---:|
| `PackServer.java` | new: HTTP server, token auth, listing page, range | 260 |
| `HttpPackSource.java` | new: `PackImport.Source` over HTTP | 150 |
| `PackServerService.java` | new: FGS, NSD registration, idle stop | 160 |
| `NsdDiscovery.java` | new: register/resolve `_ark._tcp` | 90 |
| `MainActivity.java` | + share sheet, receiver list, code entry, wiring | 170 |
| `ImportService.java` | accept an HTTP source alongside SAF | 30 |
| `AndroidManifest.xml` | service entry | 1 |
| Tests | 2 JVM classes + fixture pack | 300 |
| **Total** | 7 source files + tests | **~1,160** |

Risk: medium. The transfer path reuses the verified import pipeline, the protocol is plain HTTP, and the worst
case of a bug is a failed or repeated copy, never data loss on either phone.
