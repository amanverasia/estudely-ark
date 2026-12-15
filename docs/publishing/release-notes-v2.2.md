Estudely Ark 2.2 makes the whole library searchable and lets you copy subjects without the internet: from a USB drive or SD card, or from another phone nearby.

## What's new

- **Search every saved subject at once.** A search box on the bookshelf looks through all your saved archives and groups the results by subject. Tap a result to open that article.
- **Continue reading.** The bookshelf remembers the last articles you opened, so you can go back to them in one tap.
- **Import from a USB drive or SD card.** Point the app at a copy of the Estudely Ark desktop pack and choose which subjects to copy. The drive is only read, never changed. The app checks the pack's signed file list against the key built into the app, and checks every copied file's SHA-256 before using it.
- **Share with another phone.** Under Library settings, one phone shares its saved subjects on the same Wi-Fi or hotspot and shows a 6-character code; the other phone chooses Copy from another phone, enters the code, and copies the subjects it wants. Nothing leaves your network, and the copy goes through the same signed checks as an import. A laptop on the same network can also download the shared files from a web page.

Updating from 2.1.3 or earlier keeps your downloaded subjects and settings. The signing key is unchanged.

Android 8.0 or newer.

## Which file to download

Sizes are from the [published v2.2 assets](https://github.com/amanverasia/estudely-ark/releases/tag/v2.2).

| File | For |
|---|---|
| `EstudelyArk-2.2-arm64-v8a.apk` (76,518,177 bytes) | Most phones from the last few years |
| `EstudelyArk-2.2-armeabi-v7a.apk` (69,112,621 bytes) | Older or low-cost phones (32-bit) |
| `EstudelyArk-2.2-universal.apk` (206,673,561 bytes) | Any phone; good for passing on to others |
| `EstudelyArk-2.2-x86_64.apk` (75,404,047 bytes) | Emulators and x86 tablets |

## Check the download

Signing certificate (SHA-256), unchanged: `9c:f9:43:2f:42:70:f8:c3:a5:4c:67:7b:34:9b:31:9e:a2:98:1d:93:fb:22:7e:1f:48:3f:a4:7d:e6:80:44:7d`

```sh
sha256sum -c SHA256SUMS
apksigner verify --print-certs EstudelyArk-2.2-universal.apk
```

## Known limits

- Phone-to-phone sharing copies whole subjects only, and both phones need Estudely Ark 2.2 or newer.
- Phone-to-phone sharing uses plain HTTP on your local network; the files are protected by the signature and per-file checks, not by encryption.
- No turn-by-turn directions on the map.
- English only for now.

Licence: GPL-3.0-or-later. [Privacy policy](https://ark.esdy.cc/privacy).
