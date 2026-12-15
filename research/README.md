# Release research

These files record upstream listings and measurements. Start with the [candidate manifest](../manifest/README.md) to see which items ship.

- [Size evidence](candidate_size_evidence.tsv) records dated checks. [ZIM sizes](zim_sizes.tsv) supplies checksums and lengths for the download generator.
- [Hesperian links](hesperian_urls.txt) and [size estimates](hesperian_sizes.tsv) include two unavailable PDFs. The [chapter list](../manifest/hesperian.tsv) selects the shipped files.
- [Organic Maps country index](om_countries_261110.json) comes from the matching APK. Both release generators check its version.
- The Kiwix listings, model trees and reader inventories are historical snapshots. Review upstream changes before replacing a pinned asset.

Run the [offline release tests](../scripts/ci/test_release_inputs.py) after changing a generator input.
