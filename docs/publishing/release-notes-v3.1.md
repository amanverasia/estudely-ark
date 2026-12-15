Estudely Ark 3.1 opens on **Quick Find**. Type a title or topic to find a saved book, PDF chapter or article. If you haven’t saved any books yet, you can search the built-in catalogue offline.

## What’s new

- **Search or ask.** Switch to **Ask Ark** to find passages in your saved books. Tap a source to read the original article or PDF page. This experimental search can miss answers.
- **Repeat a search.** Ark keeps up to four recent searches on your phone. Tap one to run it again, or use **Clear** and **Undo**. Ask Ark questions never appear in this list.
- **Keep your place.** Use the bottom bar to switch between **Search**, **Library** and **Downloads**. Open **Tools** over a search or reader, then close it to return to the same spot.
- **Check what’s ready offline.** Tools shows your library’s status and brings together the map, study cards, nearby sharing, bookmarks and notes, drive import and reading backups.
- **Read on smaller screens.** The new light and dark layouts support English and Hindi controls. Article results and PDF read-aloud controls leave more room for reading with large text.

Android 8.0 or newer. Install 3.1 over your existing copy to keep your library, reading progress and paused downloads. The same signed v1 desktop pack works with 3.1.

## Which file to download

| File | For |
|---|---|
| `EstudelyArk-3.1-arm64-v8a.apk` | Most recent phones |
| `EstudelyArk-3.1-armeabi-v7a.apk` | Older 32-bit phones |
| `EstudelyArk-3.1-universal.apk` | All supported architectures, useful for sharing offline |
| `EstudelyArk-3.1-x86_64.apk` | x86_64 tablets and emulators |

## Check the download

Download `SHA256SUMS` alongside your APK. For example, for the universal APK:

```sh
sha256sum --check --ignore-missing SHA256SUMS
apksigner verify --print-certs EstudelyArk-3.1-universal.apk
```

Signing certificate (SHA-256): `9cf9432f4270f8c3a54c677b349b319ea2981d93fb227e1f483fa47de680447d`

## Before you share

- Nearby transfers use unencrypted HTTP. Use a trusted network. Anyone on that network with your code or browser link can access the offered books. If you offer the APK, it is available without a code. Stop sharing when finished.
- Reading backups contain personal data in an unencrypted file. Keep it private. The books, download queue and saved map pins stay on the original device.

Licence: GPL-3.0-or-later. [Privacy policy](https://ark.esdy.cc/privacy).
