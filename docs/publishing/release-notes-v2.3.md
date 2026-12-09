Estudely Ark 2.3 lets you pause and resume each subject on its own, and shows live connection details while downloading.

## What's new

- **Pause one subject, keep the rest going.** Every subject in Downloads has its own pause and play button. A paused subject keeps what it has already downloaded and is left alone until you resume it. The main button now pauses or resumes everything ("Pause all", "Resume", "Resume all").
- **Resume just one.** When everything is paused, tapping play on one subject starts only that subject.
- **Connection details.** While downloading, a new Connection card shows download and upload speed, connected peers (and how many have the full library), time left, DHT nodes and what this session received and shared. It also says where the files are coming from: other copies of the library, or the Internet Archive backup (with its own speed and the file in progress).
- **Speed in the notification.** The download notification now shows the current speed.

Updating from 2.2.1 or earlier keeps your downloaded subjects and settings. The signing key is unchanged.

Android 8.0 or newer.

## Which file to download

| File | For |
|---|---|
| `EstudelyArk-2.3-arm64-v8a.apk` (77 MB) | Most phones from the last few years |
| `EstudelyArk-2.3-armeabi-v7a.apk` (69 MB) | Older or low-cost phones (32-bit) |
| `EstudelyArk-2.3-universal.apk` (207 MB) | Any phone; good for passing on to others |
| `EstudelyArk-2.3-x86_64.apk` (75 MB) | Emulators and x86 tablets |

## Check the download

Signing certificate (SHA-256), unchanged: `9c:f9:43:2f:42:70:f8:c3:a5:4c:67:7b:34:9b:31:9e:a2:98:1d:93:fb:22:7e:1f:48:3f:a4:7d:e6:80:44:7d`

```sh
sha256sum -c SHA256SUMS
apksigner verify --print-certs EstudelyArk-2.3-universal.apk
```

## Known limits

- Phone-to-phone sharing can show the wrong address when the phone also has mobile data or a VPN on; a fix is being worked on.
- Resuming after a full stop with a different set of paused subjects re-checks the files already on the phone before downloading continues.
- While files come from the Internet Archive, a subject's own progress bar moves only when a whole file finishes.
- Phone-to-phone sharing uses plain HTTP on your local network; the files are protected by the signature and per-file checks, not by encryption.
- English only for now.

Licence: GPL-3.0-or-later. [Privacy policy](https://ark.esdy.cc/privacy).
