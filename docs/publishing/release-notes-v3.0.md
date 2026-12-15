Estudely Ark 3.0 lets you save a single book, study it offline and share it with someone who doesn't have Ark.

## What's new

- **Start small.** Browse 482 books and chapters and the India map. Pick individual titles, edit a starter collection or download a complete subject. Set a storage budget and review the size first.
- **Save and study.** Bookmark articles and PDF pages, make notes, highlight text and organise reading lists. Turn a bookmark into a flashcard, set a daily goal and practise with reviews or quizzes.
- **Listen offline.** Read articles and text PDFs aloud with an installed offline Android voice. Pause, change speed and follow the current passage.
- **Share a nearby library.** Choose which saved books or subjects to offer. Use Wi-Fi or a local hotspot. Pair by QR or code, compare the offer and resume interrupted copies. Visitors can read in a browser. Single-APK installations can also offer the app itself.
- **Use the map offline.** Save places, measure straight-line distances and find nearby facilities in the local index. Ask for a GPS fix when you want one, or browse without location permission.
- **Check and move your library.** See what will work offline, verify files, and reuse matching books from a signed Ark folder. Back up your reading and study data to a file, then preview a merge or replacement on another phone.
- **Try Ask Ark.** Ask a short question in English or Hindi. Ark searches passages on your phone and links to the original article or PDF page. This experimental search checks a limited selection and can miss answers.

Android 8.0 or newer. Update over your existing installation to keep your library, reading progress and paused downloads. The same signed v1 desktop pack works with 3.0.

## Which file to download

| File | For |
|---|---|
| `EstudelyArk-3.0-arm64-v8a.apk` | Most recent phones |
| `EstudelyArk-3.0-armeabi-v7a.apk` | Older 32-bit phones |
| `EstudelyArk-3.0-universal.apk` | All supported architectures, useful for sharing offline |
| `EstudelyArk-3.0-x86_64.apk` | x86_64 tablets and emulators |

## Check the download

Download `SHA256SUMS` alongside your APK. For example, for the universal APK:

```sh
sha256sum --check --ignore-missing SHA256SUMS
apksigner verify --print-certs EstudelyArk-3.0-universal.apk
```

Signing certificate (SHA-256): `9cf9432f4270f8c3a54c677b349b319ea2981d93fb227e1f483fa47de680447d`

## Before you share

- Nearby transfers use unencrypted HTTP. Use a trusted network. Anyone on that network with your code or browser link can access the offered books. If you offer the APK, it is available without a code. Stop sharing when finished.
- Reading backups contain personal data in an unencrypted file. Keep it private. The books, download queue and saved map pins stay on the original device.
- The current books are in English. Hindi, Gujarati, Marathi and Tamil topic shortcuts help find English titles. Speech needs an installed offline voice for the text's language. Scanned pages without text cannot be searched or read aloud.
- The map and facility index are snapshots. Coverage varies and straight-line distances are not travel directions.

Licence: GPL-3.0-or-later. [Privacy policy](https://ark.esdy.cc/privacy).
