Estudely Ark 2.3.1 fixes phone-to-phone sharing over Wi-Fi.

## What's fixed

- **The right address.** Under Share with another phone, the address shown was often the phone's mobile-data or VPN address, which the other phone can't reach. The app now shows the Wi-Fi address first, then this phone's own hotspot, USB or Bluetooth tethering, or another local network. It never shows a mobile-data or VPN address.
- **Every usable address.** If the phone is on Wi-Fi and is also a hotspot, both addresses are listed, each labelled, for example `192.168.1.5:8080 (Wi-Fi)`.
- **Clear advice when there's no Wi-Fi.** The sharing sheet keeps its address up to date while it's open. With no Wi-Fi or hotspot it says: connect both phones to the same Wi-Fi, or turn on this phone's hotspot and join it from the other phone.

Updating from 2.3 or earlier keeps your downloaded subjects and settings. The signing key is unchanged.

Android 8.0 or newer.

## Which file to download

| File | For |
|---|---|
| `EstudelyArk-2.3.1-arm64-v8a.apk` | Most phones from the last few years |
| `EstudelyArk-2.3.1-armeabi-v7a.apk` | Older or low-cost phones (32-bit) |
| `EstudelyArk-2.3.1-universal.apk` | Any phone; good for passing on to others |
| `EstudelyArk-2.3.1-x86_64.apk` | Emulators and x86 tablets |

## Check the download

Signing certificate (SHA-256), unchanged: `9c:f9:43:2f:42:70:f8:c3:a5:4c:67:7b:34:9b:31:9e:a2:98:1d:93:fb:22:7e:1f:48:3f:a4:7d:e6:80:44:7d`

```sh
sha256sum -c SHA256SUMS
apksigner verify --print-certs EstudelyArk-2.3.1-universal.apk
```

## Known limits

- Phone-to-phone sharing still needs the code typed on the other phone; scanning a QR code instead is being looked at.
- Sharing with the phone as its own hotspot is covered by automated tests but hasn't been tried on a real phone yet.
- Phone-to-phone sharing uses plain HTTP on your local network; the files are protected by the signature and per-file checks, not by encryption.
- Resuming after a full stop with a different set of paused subjects re-checks the files already on the phone before downloading continues.
- English only for now.

Licence: GPL-3.0-or-later. [Privacy policy](https://ark.esdy.cc/privacy).
