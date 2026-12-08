# ark.esdy.cc

Static page for Estudely Ark, served by Cloudflare Workers static assets.

The home page's "Check a file on this device" control uses `public/verify.js`: an incremental SHA-256 in plain JavaScript that reads files in 2 MB chunks, entirely in the browser.

```sh
cp release/Estudely-Ark-v1.0-2026-11.torrent site/public/   # git-ignored; the page links to it
cd site && CLOUDFLARE_API_TOKEN=... npx wrangler@4 deploy
```
