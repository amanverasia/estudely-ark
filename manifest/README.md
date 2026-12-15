# Candidate manifest

In [`candidates.tsv`](candidates.tsv), a row with a `filename` gives the direct asset URL in `source_url` and the basename used in the release downloads directory. Kiwix download URLs may redirect to a mirror. The two collection rows leave `filename` empty. Their source URLs point to the upstream listing or directory.

[`hesperian.tsv`](hesperian.tsv) gives the direct URL and filename for each of the 432 PDFs in the release, grouped by book. The [upstream listing snapshot](../research/hesperian_urls.txt) also includes two files that returned 404 (`en_hcwd_2026_bm.pdf` and `en_midw_2026_bm.pdf`). Organic Maps region filenames come from the APK country index for the data version.

The meaning of `version` depends on the row family.

| Row family | Meaning of `version` |
| --- | --- |
| Kiwix ZIM archives (`source_url` ending in `.zim`) | Archive snapshot month (`YYYY-MM`), as shown in the filename. |
| Kiwix readers and tools (`kiwix_*`) | Upstream software release number, such as `3.14.1`. Asset names can add a prefix such as `v`. |
| miniserve (`miniserve_*`) | Upstream release number. Each platform has a separate asset and checksum. |
| llama.cpp (`llamacpp_*`) | Upstream build tag, such as `b12379`. |
| Hugging Face models and projectors (`gemma4_*`) | Seven-character commit prefix for display. Read the full commit from the `/resolve/<commit>/` segment of `source_url`. |
| Organic Maps APK (`organicmaps_apk`) | App release number, such as `2026.11.11-39`. The full GitHub release tag in the asset URL includes `-android`. |
| Organic Maps data (`organicmaps_india`) | Map data version, such as `261110`, shared by the CDN path and the APK country index. |
| Protomaps extract (`protomaps_india_z14`) | Date of the source planet build (`YYYYMMDD`). The recorded URL points to the mirrored India extract. |
| OpenStax PDFs (`openstax_*`) | Month the upstream PDF was checked (`YYYY-MM`). Edition labels, where present, are in the book title. The URL can serve updated bytes. |
| Hesperian collection (`hesperian_en_all`) | Human-readable range of per-book edition years. See [the chapter manifest](hesperian.tsv) for individual books. |

To check for byte changes at a source, compare SHA-256 when a checksum is recorded. A size change can flag drift, but equal sizes alone cannot establish that the bytes match. The [size evidence](../research/candidate_size_evidence.tsv) records dated metadata checks by candidate ID.

## How to read `bytes_basis`

- `github-api` and `hf-api` record asset sizes reported by GitHub and Hugging Face.
- `http-content-length` records the server’s reported byte count. A parenthetical note identifies a mirror when applicable.
- `upstream-index (APK countries.json + HEAD)` combines the Organic Maps country index with HTTP metadata for shared map files.
- `etag-estimate` uses Hesperian’s server-specific ETag format to estimate file lengths. Use the signed manifest for shipped file sizes.
