Estudely Ark 2.4 adds a Hindi interface, new ways to read PDFs and more control over downloads.

## What's new

- **Hindi and English.** Ark follows your phone's language. On Android 13 or newer, you can choose a language just for Ark under Settings → Apps → Estudely Ark → Language. Books and maps keep their original language.
- **PDF navigation.** Tap the page number to jump to a page. Open the document outline to follow chapter links, or select and copy text from the current page. These last two options depend on what the PDF includes. Scans without a text layer have no selectable text.
- **Download controls.** Pause or stop waiting for a connection from the notification. Retry a failed subject, remove several subjects at once or free up space from unfinished downloads.
- **Reading and sharing settings.** Change search limits, the PDF cache size and automatic sharing hours. You can clear reading history and saved PDF pages separately.
- **Accessibility.** Larger touch targets and clearer screen reader labels make controls and download progress easier to follow.

## What's fixed

- Download progress now updates while files arrive from the Internet Archive. Wi-Fi-only downloads wait when Android reports a metered connection, including a metered VPN.
- Long phone-to-phone transfers no longer time out as idle while data is still flowing. Ark prevents conflicting changes to files during sharing, imports and storage moves.
- Rotating the phone keeps search results, reader position and transfer selections. Searches run in the background, and starting a new search cancels the old one.
- Tall PDF pages use less memory to avoid crashes. Moving the library to another storage location preserves saved PDF pages.
- Small books now show their size in KB or bytes instead of appearing empty.

Android 8.0 or newer. Update over your existing installation to keep your library. No new desktop pack is needed.

## Which file to download

| File | For |
|---|---|
| `EstudelyArk-2.4-arm64-v8a.apk` | Most recent phones |
| `EstudelyArk-2.4-armeabi-v7a.apk` | Older 32-bit phones |
| `EstudelyArk-2.4-universal.apk` | All supported architectures, useful for sharing offline |
| `EstudelyArk-2.4-x86_64.apk` | x86_64 tablets and emulators |

## Check the download

Download `SHA256SUMS` alongside your APK. For example, for the universal APK:

```sh
sha256sum --check --ignore-missing SHA256SUMS
apksigner verify --print-certs EstudelyArk-2.4-universal.apk
```

Signing certificate (SHA-256): `9cf9432f4270f8c3a54c677b349b319ea2981d93fb227e1f483fa47de680447d`

## Known limits

- To copy between phones, connect both to the same local network and enter the pairing code. The transfer uses plain HTTP. Ark checks the signed file list and each file's hash, but the connection isn't encrypted.
- After a full stop, changing which subjects are paused can cause Ark to recheck existing files before continuing.

Licence: GPL-3.0-or-later. [Privacy policy](https://ark.esdy.cc/privacy).
