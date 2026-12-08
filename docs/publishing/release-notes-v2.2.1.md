Estudely Ark 2.2.1 fixes USB/SD import when choosing a parent drive folder and lets phones that received subjects offline share them onward and re-check their library.

## What's new

- **Import from a drive root or wrapper folder.** Choosing a drive or parent folder that holds `Estudely-Ark-v1.0-2026-11/` now passes the resolved pack folder to the importer and shows the pack folder name in the import sheet.
- **Share and re-check imported libraries offline.** Importing subjects now also saves the verified `MANIFEST.tsv` and `MANIFEST.tsv.sig` locally, so a phone that has never downloaded over the internet can share imported subjects with another phone and run "Check my library again".
- **Notification prompt for import and sharing.** On Android 13 and newer, starting an import or sharing with another phone now asks for notification permission so progress notifications can appear cleanly.

Updating from 2.2 or earlier keeps your downloaded subjects and settings. The signing key is unchanged.

Android 8.0 or newer.

## Which file to download

| File | For |
|---|---|
| `EstudelyArk-2.2.1-arm64-v8a.apk` (77 MB) | Most phones from the last few years |
| `EstudelyArk-2.2.1-armeabi-v7a.apk` (69 MB) | Older or low-cost phones (32-bit) |
| `EstudelyArk-2.2.1-universal.apk` (207 MB) | Any phone; good for passing on to others |
| `EstudelyArk-2.2.1-x86_64.apk` (75 MB) | Emulators and x86 tablets |

## Check the download

Signing certificate (SHA-256), unchanged: `9c:f9:43:2f:42:70:f8:c3:a5:4c:67:7b:34:9b:31:9e:a2:98:1d:93:fb:22:7e:1f:48:3f:a4:7d:e6:80:44:7d`

```sh
sha256sum -c SHA256SUMS
apksigner verify --print-certs EstudelyArk-2.2.1-universal.apk
```

## Known limits

- Phone-to-phone sharing copies whole subjects only, and both phones need Estudely Ark 2.2 or newer.
- Phone-to-phone sharing uses plain HTTP on your local network; the files are protected by the signature and per-file checks, not by encryption.
- No turn-by-turn directions on the map.
- English only for now.

Licence: GPL-3.0-or-later. [Privacy policy](https://ark.esdy.cc/privacy).
