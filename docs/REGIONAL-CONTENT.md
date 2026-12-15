# Regional books: Android discovery and the next signed pack

**15 December 2026 · metadata review only.** Android 3.0 can help someone find a
book using their own script. It still uses the signed v1 pack. **None of the
regional archives below is in v1.** No candidate payload was downloaded, opened
or independently hashed for this review.

## What readers can do now

In **Browse books → All languages**, the numbers describe the whole pack, before
the subject, format and search filters. The [v1 manifest](../android/app/src/test/resources/MANIFEST.tsv)
accounts for 482 English items: 432 Hesperian chapter PDFs (`en_`), the 18
English OpenStax PDFs and 32 English ZIMs (including Simple English). The other
item is the complete India map. It has no book-language tag; the
[viewer](../src/mapviewer/index.html) requests English labels. A place name in a
local script is not a translated map or book.

Selecting हिन्दी, ગુજરાતી, मराठी or தமிழ் currently shows **zero** and explains
the gap in the selected language and the app language. Choose an English topic
explicitly, or show all English books. These shortcuts reset the other filters,
keep the cart and never start a download. A reader can also type a keyword
directly with **All languages** selected:

| हिन्दी | ગુજરાતી | मराठी | தமிழ் | Matching English title(s) in v1 |
|---|---|---|---|---|
| पानी | પાણી | पाणी | தண்ணீர் | Water Treatment Library |
| भोजन | ખોરાક | अन्न | உணவு | Food preparation library |
| गणित | ગણિત | गणित | கணிதம் | Wikipedia Mathematics |
| मरम्मत | સમારકામ | दुरुस्ती | பழுதுபார்ப்பு | iFixit repair guides, Restarters repair wiki |

This is a small offline keyword index, not machine translation or a search of
article bodies. Book titles and contents retain their original language. The
filter survives screen recreation and is independent of Android's app-language
setting. English and Hindi are the app UI languages. The three other scripts
have discovery help only; all four guides ship in the base resources so an
offline install does not depend on fetching a language pack.

## Candidates, not downloads

Start with a dictionary for word lookup and classroom simulations for each
language. Offer the larger encyclopaedia separately for readers who have the
space. [Kiwix describes `nopic`](https://get.kiwix.org/en/faq/#catalog) as full
Wikipedia articles without pictures, unlike the introductions in `mini`.
Wiktionary is a community dictionary, not a guaranteed bilingual course. The
small Gujarati and Marathi editions particularly need a coverage check. A PhET
language tag does not establish that every simulation, control or help screen
has been translated.

**Evidence, retrieved 2026-12-15.** The dates are the file dates in the Kiwix
[Wikipedia](https://download.kiwix.org/zim/wikipedia/),
[Wiktionary](https://download.kiwix.org/zim/wiktionary/) and
[PhET](https://download.kiwix.org/zim/phet/) directories. Each filename links to
the small upstream Metalink, **not the archive**. The exact bytes and SHA-256
are the `<size>` and whole-file `<hash type="sha-256">` published there, not
rounded directory sizes, edition dates inferred from metadata generation time,
or local measurements. The source URL is the corresponding directory URL plus
the filename. Recheck before selection; Kiwix rotates editions.

| Language | ZIM (metadata link) | File date | Bytes | Upstream SHA-256 |
|---|---|---|---:|---|
| Hindi | [wiktionary_hi_all_nopic_2026-10.zim](https://lb.download.kiwix.org/zim/wiktionary/wiktionary_hi_all_nopic_2026-10.zim.meta4) | 2026-10-15 | 107510708 | `e6d67362dce765b32ef7f42be11610682c409caac5dbe05dea1142027d7f8b2d` |
| Hindi | [phet_hi_all_2026-11.zim](https://lb.download.kiwix.org/zim/phet/phet_hi_all_2026-11.zim.meta4) | 2026-11-23 | 109768317 | `89f21b2d82b9802291ecb0af7185a7946f2b7520626dc02264239bd2607e8b60` |
| Hindi | [wikipedia_hi_all_nopic_2026-10.zim](https://lb.download.kiwix.org/zim/wikipedia/wikipedia_hi_all_nopic_2026-10.zim.meta4) | 2026-10-05 | 917954595 | `fa9799af024645f52bc96fbbd3d74b87c4c198ad646671dfda3fbe2572f9ba72` |
| Gujarati | [wiktionary_gu_all_nopic_2026-10.zim](https://lb.download.kiwix.org/zim/wiktionary/wiktionary_gu_all_nopic_2026-10.zim.meta4) | 2026-10-16 | 2538450 | `9c4bdc1de42aced37c146637df46e3773603f723e67e02ebb10c5d763b0342f4` |
| Gujarati | [phet_gu_all_2026-11.zim](https://lb.download.kiwix.org/zim/phet/phet_gu_all_2026-11.zim.meta4) | 2026-11-23 | 106314638 | `65ac633740bd9fde74b4dc11ad2f05616311d372a9adfb1477379abea229940e` |
| Gujarati | [wikipedia_gu_all_nopic_2026-10.zim](https://lb.download.kiwix.org/zim/wikipedia/wikipedia_gu_all_nopic_2026-10.zim.meta4) | 2026-10-13 | 117835531 | `ea64950b59d535a16c6ddf257c7e4b0d894018641bc33bde0e68ca1c0294548c` |
| Marathi | [wiktionary_mr_all_nopic_2026-10.zim](https://lb.download.kiwix.org/zim/wiktionary/wiktionary_mr_all_nopic_2026-10.zim.meta4) | 2026-10-16 | 2803501 | `ccf652655aa38c66b33073a0c1077fd4b38ff3240ab07eb9801e1c6fc871f0b5` |
| Marathi | [phet_mr_all_2026-11.zim](https://lb.download.kiwix.org/zim/phet/phet_mr_all_2026-11.zim.meta4) | 2026-11-23 | 80139538 | `5b98e35d7852f76153fd2fa96ceec728215696dda8f3a574e82d596d713386f0` |
| Marathi | [wikipedia_mr_all_nopic_2026-10.zim](https://lb.download.kiwix.org/zim/wikipedia/wikipedia_mr_all_nopic_2026-10.zim.meta4) | 2026-10-06 | 389894206 | `074806d650c12602e777820273163fe26164a6f551e5f73fd6b4c8a431ee461a` |
| Tamil | [wiktionary_ta_all_nopic_2026-09.zim](https://lb.download.kiwix.org/zim/wiktionary/wiktionary_ta_all_nopic_2026-09.zim.meta4) | 2026-09-24 | 256597814 | `b349f9a4c42f782f9fbd9924c6850a34a5880c3a1e6828c5186a274b129db1af` |
| Tamil | [phet_ta_all_2026-11.zim](https://lb.download.kiwix.org/zim/phet/phet_ta_all_2026-11.zim.meta4) | 2026-11-23 | 81152037 | `70a1db61f35dfdf82378ccd8801713aad9bd3ada4865ba2dab9b545fdf9c5083` |
| Tamil | [wikipedia_ta_all_nopic_2026-06.zim](https://lb.download.kiwix.org/zim/wikipedia/wikipedia_ta_all_nopic_2026-06.zim.meta4) | 2026-06-15 | 1020713151 | `460bbd2d6b680441ffd40e3bed767a54f991157a34559451db3027118b4f3d3c` |

The upstream sizes sum to **746,825,003 bytes** for all eight dictionary and
simulation files, plus **2,446,397,483 bytes** for the four Wikipedias. All
twelve would add **3,193,222,486 bytes (3.19 decimal GB)** of ZIM payload,
before credits, manifests or torrent padding. These are planning totals.

### Credit and redistribution

- Credit the contributors of each individual Wikipedia and Wiktionary edition
  (`hi`, `gu`, `mr`, `ta`), and Kiwix for the ZIM packaging. Preserve article
  source URLs, author/history links, import notices and licences. Include the
  [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/) notice and
  identify adaptations. Check any exceptions, embedded media and additional
  credits against the edition and [Wikimedia's reuse terms](https://foundation.wikimedia.org/wiki/Policy:Terms_of_Use/en#7._Licensing_of_Content).
- For the PhET Interactive Simulations project at the University of Colorado
  Boulder, preserve translation credits and embedded notices. Keep distribution
  free, non-commercial and ad-free. Include the [required attribution](https://phet.colorado.edu/en/licensing#attribution-requirements)
  beside the simulations, as well as in the pack credits: “Simulation by PhET
  Interactive Simulations, University of Colorado Boulder, licensed under
  [CC BY-NC 4.0](https://creativecommons.org/licenses/by-nc/4.0/) (https://phet.colorado.edu).”
  Promotional use of the brand needs separate permission.

## Path into a signed release

1. Obtain approval for the selection and download budget. Pin each chosen
   source URL, edition, exact bytes, measurement basis and upstream hash in the
   candidate inventory. Download into fresh staging, verify size and SHA-256,
   then inspect the actual language, title, quality, publication date and
   credits. If metadata changes, review the replacement rather than silently
   substituting it.
2. Plan optional per-language subjects in the **next versioned pack**, with
   individual ZIMs selectable on Android. Update the release generators,
   offline catalogue, item credits, module labels and test fixtures together.
   Keep v1 immutable. Do not add unverified URLs or download entries to the app.
3. Follow the [desktop release procedure](publishing/DESKTOP-RELEASE.md):
   build into a new directory, independently hash each file into `MANIFEST.tsv`,
   have the maintainer sign it offline, and verify against the pinned release
   key. Check the new pack offline before any approved publication. Reserve
   and fully verify the approved web seed before making the hybrid torrent.
   Sync its copies and metadata with `scripts/sync_torrent.sh` and `--check`.
4. Confirm Android verifies the manifest signature and each selected file's
   hash over torrent, drive import and nearby copy. Check the upgrade path with
   a partially downloaded v1 library, including saved reading positions. Only
   describe the regional books as available once the signed release includes them.

**Checks still needed.** Fluent readers should review the guides and keywords
in all four languages. On physical phones, check input, conjuncts, vowel signs,
TalkBack, large text and a narrow landscape screen in both UI languages. In
airplane mode, select a regional filter, rotate, follow each shortcut, review
the cart, go back and clear filters. After candidate downloads are approved,
also test native-script title and full-text search, missing glyphs, cross-links,
dictionary coverage, simulation controls and any external requests offline.
