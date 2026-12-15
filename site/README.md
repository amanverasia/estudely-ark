# ark.esdy.cc

Static page for Estudely Ark, served by Cloudflare Workers static assets.

The home page's "Check a file on this device" control uses `public/verify.js`: an incremental SHA-256 in plain JavaScript that reads files in 2 MB chunks, entirely in the browser.

The release torrent is tracked in `public/` and is available when deploying from a clean checkout.

```sh
cd site
# On macOS with Homebrew Node, use the system CA bundle.
export NODE_EXTRA_CA_CERTS=/etc/ssl/cert.pem
npx wrangler@4 deploy
```

When updating the release torrent, run `scripts/sync_torrent.sh` from the repository root. It verifies the copies against `release/*.torrent.json` and updates the magnet, torrent size, SHA-256 and both info hashes in `public/index.html`. Run `scripts/sync_torrent.sh --check` after syncing to verify all copies, including the local copy in `release/`, and check the published key fingerprint.

Fonts and the social image are cached for a year. If their bytes change, update the first eight SHA-256 digits in the font query strings or the social image filename, metadata and `_headers` rule. The image comes from `fastlane/metadata/android/en-US/images/featureGraphic.png`. Add new public HTML pages to `public/sitemap.xml` using their canonical extensionless URLs.

Run `python3 -I site/check_pack_sizes.py` from the repository root to check the v1 size copy against the recorded manifests. The site needs no build for this check.
