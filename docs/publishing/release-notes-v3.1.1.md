Estudely Ark 3.1.1 has smaller Android installers and keeps more of your library available when a download or copy stops.

## What’s new

- **Read finished books sooner.** Open a verified book while other downloads continue. If a chapter fails a library check, you can still read the chapters that passed.
- **Keep what you’ve saved.** Cancelling a subject upgrade protects books you already had. Ark can check your files offline even if the local copy of the signed file list is missing.
- **Copy books from a partial pack.** If a drive has no complete subjects, choose **Reuse an Ark edition** to find individual books. Interrupted imports keep the books already checked.
- **Protect reading data.** Ark recovers interrupted restores and warns when a note has changed elsewhere. If your reading data is too large for one backup, you can save a ZIP of separate backups.
- **Find and read more reliably.** This update fixes stale map results, PDF zoom, missing articles and some unrelated Ask Ark citations. It also improves progress announcements in English and Hindi.

Android 8.0 or newer. Install this update over your existing copy to keep your library and reading data. The same signed v1 desktop pack works with 3.1.1.

## Which file to download

| File | For |
|---|---|
| `EstudelyArk-3.1.1-arm64-v8a.apk` | Most recent phones running 64-bit Android on ARM |
| `EstudelyArk-3.1.1-armeabi-v7a.apk` | Phones running 32-bit Android on ARM |
| `EstudelyArk-3.1.1-universal.apk` | All supported architectures. Choose this if you’re unsure or sharing offline. |
| `EstudelyArk-3.1.1-x86_64.apk` | x86_64 tablets and emulators |

## Check the download

Download `SHA256SUMS` alongside your APK. For example, for the universal APK:

```sh
sha256sum --check --ignore-missing SHA256SUMS
apksigner verify --print-certs EstudelyArk-3.1.1-universal.apk
```

Signing certificate (SHA-256): `9cf9432f4270f8c3a54c677b349b319ea2981d93fb227e1f483fa47de680447d`

## Before you share

- Nearby transfers use unencrypted HTTP. Use a trusted network. Anyone on that network with your code or browser link can access the offered books. If you offer the APK, it is available without a code. Stop sharing when finished.
- Reading backups and ZIP exports contain unencrypted personal data. Keep them private. Books, the download queue and saved map pins stay on the original device.

Licence: GPL-3.0-or-later. [Privacy policy](https://ark.esdy.cc/privacy).
