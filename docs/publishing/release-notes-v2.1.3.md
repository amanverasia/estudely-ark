Estudely Ark 2.1.3 keeps archive reading responsive and frees memory cleanly when you leave a book.

## What's new

- **Background archive search and cleaner results.** Searching inside a ZIM archive now runs on a worker thread with a "Searching…" indicator, drops stale results from older queries, and reads from `SearchIterator.next()` directly so the top full-text match is kept and libzim end-iterator exceptions no longer trigger.
- **Native memory freed on close.** `ZimWebClient` now guards archive reads behind a read/write lock and disposes the archive off the UI thread after destroying the WebView when leaving the reader.
- **Background PDF extraction and cache tidy-up.** PDFs opened from inside ZIM archives are written to the cache on the worker thread via a temporary file, and cached copies older than a day are removed automatically.
- **32 MiB map range cap.** The offline pack server caps each HTTP `206` response at 32 MiB (and rejects malformed `Range` headers with `416`), preventing out-of-memory allocations on large open-ended requests against `india.pmtiles`.
- **Accurate About version code.** The About screen now displays the installed APK's actual version code (such as `2132` or `2133` for ABI splits).

Updating from 2.1.2 or earlier keeps your downloaded subjects and settings. The signing key is unchanged.

Android 8.0 or newer.

## Which file to download

| File | For |
|---|---|
| `EstudelyArk-2.1.3-arm64-v8a.apk` (76 MB) | Most phones from the last few years |
| `EstudelyArk-2.1.3-armeabi-v7a.apk` (69 MB) | Older or low-cost phones (32-bit) |
| `EstudelyArk-2.1.3-universal.apk` (207 MB) | Any phone; good for passing on to others |
| `EstudelyArk-2.1.3-x86_64.apk` (75 MB) | Emulators and x86 tablets |

## Check the download

Signing certificate (SHA-256), unchanged: `9c:f9:43:2f:42:70:f8:c3:a5:4c:67:7b:34:9b:31:9e:a2:98:1d:93:fb:22:7e:1f:48:3f:a4:7d:e6:80:44:7d`

```sh
sha256sum -c SHA256SUMS
apksigner verify --print-certs EstudelyArk-2.1.3-universal.apk
```

## Known limits

- No turn-by-turn directions on the map.
- English only for now.

Licence: GPL-3.0-or-later. [Privacy policy](https://ark.esdy.cc/privacy).
