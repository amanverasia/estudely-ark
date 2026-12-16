# Android release checklist

Follow these steps for each release. See the [release history](../../README.md#status) and [signed 3.1.1 checks](../PROTOTYPE-RESULTS.md#android-311-signed-release-checks-16-dec-2026). Public copy and uploads need Aman's approval of the text and the destination first.

## 1. Version
- `android/app/build.gradle.kts`: raise `baseVersionCode` (for example, 3.0 = 300, 3.1 = 310) and `versionName`. Version codes come out as base x 10 + ABI: 0 universal, 1 armeabi-v7a, 2 arm64-v8a, 3 x86_64.
- Store changelog: `fastlane/metadata/android/en-US/changelogs/<code>.txt` for each of the four codes (under 500 characters).
- Release notes: `docs/publishing/release-notes-v<ver>.md`.

## 2. Build and sign

Install Android SDK Build Tools **36.0.0** via the SDK Manager or run the following commands
from the repository root.

```sh
sdkmanager "build-tools;36.0.0"
mkdir -p tools/android
cp "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK directory}/build-tools/36.0.0/lib/apksigner.jar" tools/android/
shasum -a 256 tools/android/apksigner.jar
```

The jar reports apksigner **0.9** and its SHA-256 must be
`3716d9311e55d2b0918a2fd9d54ba9e406c5f6abeea700b287f11259bc163dec`.
The signing script refuses a mismatch, including with `--force`. When updating Build Tools,
verify the replacement jar against the official SDK package and update the revision and digest in
`scripts/sign_apk.sh` and this checklist together.

1. `scripts/android_sync.sh assembleRelease bundleRelease` (build machine). Both machines need rsync. Install NDK `28.2.13676358` (r28c) alongside SDK 36 first. The incremental mirror removes deleted sources and keeps Gradle caches. Release tasks refuse a dirty working tree by default and run `clean` before building. For an isolated release, set the same `ARK_BUILD_SUFFIX` on the build and signing commands. Preserve the [native symbol archive and R8 mapping](../../android/README.md#release-packages) privately before cleaning. Check two clean unsigned builds for byte equality, validate the bundle and run `zipalign -c -P 16 4` on all four APKs. Use `scripts/sign_apk.sh --dry-run` to check the version and list the unsigned files first.
   - R8 retains the libzim and libtorrent4j bindings. Smoke-test torrent loading, archive search and a ZIM reader in the shrunk release before publishing. Keep the Gradle wrapper JAR checksum in the Android workflow in sync with Gradle's published checksum when upgrading the wrapper.
2. `scripts/sign_apk.sh` on the signing machine (if the unsigned files were already copied into `release/android/v<ver>/unsigned/`, e.g. with `wormhole send`, it uses them when their SHA-256 matches the build machine's; otherwise it fetches with scp): asks for the keystore password, signs with `--alignment-preserved` (keeps the build's bytes, so F-Droid's reproducibility check passes; the build already aligns native libraries to 16 KB), verifies, and writes the signed files, `SHA256SUMS`, and `SIGNING-TOOLS.txt` to `release/android/v<ver>/`. Keep the signing record with the release output. It records the Build Tools revision, apksigner version and jar digest, and the JDK version for each signing tool used.
3. Checks: every APK carries certificate `9cf9432f…447d`; `apksigcopier compare` of each signed APK against its unsigned build passes; install over the previous release on the emulator (or a phone) keeps downloaded subjects; open a subject.

## 3. GitHub release (public repository)
1. Sync the public repository: `scripts/export_public.py` into an empty folder (also refuses a dirty working tree by default so the export matches `HEAD`), clone the public repository into another empty folder, copy the export over the clone (keep its `.git`), review, commit, push. Check its `android/` matches the source that was built.
2. Tag `v<ver>` there and push the tag.
3. `gh release create v<ver>` with the four APKs, `SIGNING-TOOLS.txt`, and an APK-only `SHA256SUMS` (the signing run's file also lists the AAB, which isn't attached), notes from step 1. Compare GitHub's asset digests with the local files.
4. Site: update both ARM64 (`arm64-v8a`) and universal APK URLs, displayed version, download sizes and `SHA256SUMS` link and label in `site/public/index.html`. Use each signed APK size in decimal MB, rounded to the nearest MB. After deployment, check both URLs, sizes and checksums against the GitHub release.

## 4. F-Droid
- Submitted 17 Nov 2026: https://gitlab.com/fdroid/fdroiddata/-/merge_requests/57820 - closed unmerged on 24 Nov 2026 (its pipeline was green). F-Droid inclusion policy (https://f-droid.org/en/docs/Inclusion_Policy/, Quality Control point 6) asks for at least 3 months of active development, unless the app has proven users, the author maintains other F-Droid apps, or it is for an event; development started 17 Nov 2026, so re-open after mid-Feb 2027. Recipe `docs/publishing/fdroid-cc.esdy.ark.yml` was refreshed on 9 Dec 2026 from 2.0 to the then-current 2.3.1 (versionCodes 2311-2313); refresh it again to the latest tag when re-opening.
- After acceptance, F-Droid finds new `v*` tags itself (`UpdateCheckMode: Tags`, `UpdateCheckData` reads `baseVersionCode`, `VercodeOperation` adds the ABI digit) and builds them; `binary:` + `AllowedAPKSigningKeys` let it ship our signed APKs when its build matches.
- For tags with the native strip checks, specify `ndk: r28c` in each new build entry. Do not apply the new toolchain retroactively to older releases.
- Reproducibility was verified with fdroidserver for the original 2.0 submission (Nov 2026). The [3.1.1 checks](../PROTOTYPE-RESULTS.md#android-311-signed-release-checks-16-dec-2026) compared the signed APKs to the project's unsigned builds. Before re-opening, run the local `fdroid build` check below against the refreshed recipe and the signed release APKs, then update `docs/publishing/fdroid-merge-request.md` with the result.
- Before tagging a new release, or before re-opening the F-Droid submission, a local check is cheap: on the build machine, `fdroid build cc.esdy.ark:<code>` in `~/estudely-android/fdroiddata` (point the recipe at the new commit), then `apksigcopier compare` against the signed APKs.
- Recipe edits must match `fdroid rewritemeta` from fdroidserver master byte for byte (including trailing spaces), so push files rather than paste them in the web editor.

## 5. Google Play (live at https://play.google.com/store/apps/details?id=cc.esdy.ark)
- Play App Signing: Aman's own key (`9cf9432f…447d`) is enrolled via PEPK so Play, GitHub and F-Droid installs update each other. The same key signs uploads.
- Upload `release/android/v<ver>/EstudelyArk-<ver>.aab` to Play Console (keep track and declarations in sync).
- Store listing: text, screenshots, 512 x 512 icon and 1024 x 500 feature graphic from `fastlane/metadata/android/en-US/`.
- Privacy policy URL: https://ark.esdy.cc/privacy (`site/public/privacy.html`, live since 17 Nov 2026).
- Data safety: review the [privacy policy](../../site/public/privacy.html) and Console answers before rollout. In 3.0 include optional local QR scanning, Nearby devices and hotspot access, foreground GPS, the installed speech engine, personal backup files and the temporary local server. BitTorrent exposes the IP address to peers and trackers. Check the built APK and bundle permissions and test denial paths.
- Foreground service declaration: `FOREGROUND_SERVICE_DATA_SYNC` for the four `dataSync` services (`DownloadService` downloads, `ImportService` USB/SD and phone-to-phone imports, `PackServerService` phone-to-phone sharing, `LibraryMoveService` storage moves), with the matching Play use cases (*Network transfer: Upload or download* and *Local processing: Import or export*, as applicable) and a video showing the user action that starts each one. `SeedJob` is a `JobService`, not a foreground service, and is not declared.
- Local demo: `release/play/ark-foreground-services-v2.2.1-and-v3.0.mp4`. The first chapter shows import, sharing and downloads in 2.2.1. At 1:55 the signed 3.0 app moves two books to a virtual SD card and verifies them. The move segment shows the in-app progress dialog, not the notification shade. For notification footage, record a longer move with a larger library.
- Health apps declaration: the app contains health reference books (not a medical device, no health data).
- Content rating questionnaire; target audience 13+ or all ages.
- Free, no ads, no in-app purchases (required by the non-commercial content licences).
