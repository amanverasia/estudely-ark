# Nearby library on Android

Sharing a subject with a six-character code first shipped in 2.2. Android 3.0 adds a
choice of individual books, QR pairing, an optional local-only hotspot, a browser
reading room, app sharing and resumable transfers. These sessions are separate from
BitTorrent seeding. Neither phone needs an account or an internet connection.

## Share a book

In 3.1, tap **Tools → Nearby** to open **Nearby library** on either phone.

1. Open **Nearby library → Share with another phone**. Each offer starts empty. Choose
   verified books or whole subjects. The map, fonts, place index and viewer stay together.
2. Review the titles. If both devices are on the same trusted Wi-Fi, leave the hotspot
   off. Otherwise select **Use a local-only hotspot**. It may disconnect your Wi-Fi.
   Choose a 5, 10 (default) or 30 minute idle limit and tap **Start sharing**.
3. On the second phone, use **Nearby library → Copy from another phone → Scan QR code**.
   Scan **Pair in Ark**. If the sender started a hotspot, Android may ask you to join it.
   If scanning is unavailable, join the same Wi-Fi first, then use **Find on this Wi-Fi**
   or type the displayed address, port and code. The sender can cycle through local addresses.
4. Review the offer. **Select missing** leaves out saved books and avoids counting a
   whole subject and its individual books twice. Check the remaining bytes, then choose
   **Copy to this phone**. A size match is provisional: a damaged file can require a full copy.
5. To exchange books, use **Offer mine**. Stop the first sender, then select the return
   offer and pair in the other direction. If the hotspot closed, start another one.
   Each person chooses what to offer and what to accept. No full inventory is exchanged.

**Close** hides the panel. **Stop sharing** in Ark or the notification closes the server,
invalidates its links and releases a hotspot Ark started. Recent visitors counts distinct
successful client addresses in the last five minutes, including active requests. This is
an estimate: several readers can share an address and one device can change addresses.

## Read without Ark

Join the sender's Wi-Fi first. **Join Wi-Fi without Ark** displays a standard Wi-Fi QR
and the network details for an Ark-created hotspot. Then scan **Read in a browser** or
enter the private link in a browser. Anyone on the network with that link can read or
copy the selected titles until the session ends. Downloads and browser history can remain
on the visitor's device.

The reading room searches the offered catalogue and individual ZIM indexes. Articles
use simplified HTML with local links and resources. Interactive pages may lose features.
PDF display and the MapLibre viewer depend on browser support. The page language follows
the browser's English or Hindi preference; it does not translate the books.

**Offer the installed Ark app** is a separate choice. Single-APK installations can offer
their own package, either alone or alongside books. Split installations cannot do this.
The **Download the app** QR opens a separate page. Anyone on the network can download
that APK without pairing while it is offered. An architecture-specific APK may not fit
another device. Android controls installation. The pack signature covers library files,
not APKs. For a release APK, check the certificate in the [release notes](publishing/release-notes-v3.0.md).

## If a copy stops

- Pair again and choose the same items. A new session can resume a matching signed file,
  including from another sender. Completed items stay available.
- **Cancel** discards unfinished phone copies for that selection. To remove remaining
  partials, stop transfers and use **Library settings → Manage library storage → Remove
  interrupted copies**. Internet download stages are separate.
- For a different signed pack, Ark shows new or changed offered titles and refuses the
  direct copy. Use [Reuse an Ark edition](EDITION-UPGRADES.md) with a local drive to find
  matching files for the edition supported by this app.
- A busy library, missing SD card or insufficient free space can prevent a transfer.
  Pause downloads and finish any checks, storage moves or other transfers first.

## Connections and privacy

The camera is optional. Ark decodes frames locally with ZXing Core. Creating or joining
a hotspot uses Nearby devices on Android 13+ and location permission on Android 8–12.
Sharing never requests a position. The offline map separately requests GPS only on demand.
The QR for Ark contains the private IPv4 address, port, pairing code and, if applicable,
hotspot credentials. Keep it private. Discovery advertises the device model and port
over `_ark._tcp`, without those credentials.

[`ShareJoin`](../android/app/src/main/java/cc/esdy/ark/ShareJoin.java) uses a Wi-Fi network
specifier on Android 10+ and temporary Wi-Fi configuration on 8–9. If the process dies on
8–9, you may have to forget the network in Android settings. `NearbySession` opens requests
on the selected link, without routing the rest of the app through it. `ImportService` claims
a one-use, in-memory handoff. Pair again after process death.

Transport is **plain HTTP**. Use a trusted local network. A signature establishes which
files Ark accepts, not who can observe traffic. The sender sees requests, local addresses
and search terms. It never serves notes, highlights, study progress, saved pins or backups.
The signed manifest lists the public pack contents; the offered list describes only the
selection. The sender cannot push data onto a receiving phone.

## Implementation and checks

| Request | Response |
|---|---|
| `POST /pair` | Six-character code for a random 16-byte session token in hex. Five wrong attempts stop sharing. |
| `GET /s/<token>/` | Reading room. `book/` and `find/` use session-local book numbers. `view/` serves selected PDFs and map assets. |
| `MANIFEST.tsv`, `MANIFEST.tsv.sig`, `list` under the session | Signed edition and offered paths with sizes. |
| `GET` or `HEAD` on an offered file under the session | Whole file or one byte range. Invalid ranges return 416. |
| `/app` and `/app/Estudely-Ark.apk` | Only when the sender explicitly offers the app. |

[`PackServer`](../android/app/src/main/java/cc/esdy/ark/PackServer.java) limits work to
four workers and twelve connections, including queued ones. Active requests prevent idle
shutdown; stalled connections are closed. `ReadingRoom` keeps at most two archives open.
The server resolves file requests against a selection made from verified items, never an
arbitrary path. A browser's search or download cannot expand this selection.

The receiver checks the pinned signing key, exact edition, torrent compatibility and
offered sizes, and checks again at copy time. `PhonePartials` keys a temporary file by
the hash of the signed path, length and SHA-256. `HttpPackSource` accepts only an exact
remaining range for appending. A complete response restarts the file. `PackImport`
hashes the prefix and new bytes together, reads back and checks the complete file, then
renames it atomically. A bad prefix gets one clean retry. No partial file becomes readable.

See the [Android checks](../android/README.md), [test evidence](PROTOTYPE-RESULTS.md)
and [drive import design](IMPORT-FROM-STORAGE.md). Device checks should include both
permission paths, mobile data and VPN alongside Wi-Fi, hotspot ownership, scanning in
poor light, background copies, idle stop, reconnection, concurrent readers and throughput.
