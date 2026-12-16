# Ask Ark (experimental, Android 3.0 and later)

On the Quick Find home screen in 3.1, switch from **Search** to **Ask Ark**, enter a short
question and tap the arrow (**Find passages**). In 3.0, open
**Ask Ark** from the library instead.
The answer is up to three excerpts, each with a button to open the **source article or
PDF page**. Read the surrounding text: matching words do not establish that a passage
answers the question. When no passage qualifies, Ark says it found insufficient evidence.
After a search, **Search one book** lets you spend the search budget on a specific saved
book when you have more than one.

English and Hindi questions work without a language setting. For example, `भारत की राजधानी
क्या है?` searches for `india capital`. The small built-in glossary covers some common
terms; try the book's own words if a Hindi term is unknown. Ark quotes the source language.
It does not translate or generate an answer.

## Privacy and source checks

- `QuickFind` keeps the question, book selection and passages in memory across a
  configuration change. Switching modes clears the input. Only ordinary **Search**
  submissions go into the four recent searches on this device; **Clear** removes them.
  Questions never go to the catalogue, recent searches, saved activity state or a
  search index. Ark asks the keyboard not to learn from the field and disables autofill
  there. Opening a citation uses the normal readers and their local reading history.
- Search has no network request, model, download, analytics, background service or WebView.
  It does not read notes, highlights, unsaved files, peers or other apps. PDFBox may use
  temporary private cache space under the reader's existing limits.
- `AskLibrary.search(context, question, focus, cancelled)` runs off the UI thread. `focus`
  is `null` or a catalogue-relative book ID. The post-3.1 development build narrows a focused
  question to that verified book before probing storage. Resolve with `readableBook` before reading,
  before returning evidence and again on a citation tap. This uses Ark's saved verification
  state and current path, size and storage checks; it does not rehash every book per question.
- `AskLibrary.reader(context, hit)` returns `null` if the book is no longer readable.
  A ZIM intent carries `path`, the original opaque `entry` and `bookmark=true` to refuse
  a missing entry. A PDF intent carries `path` and `PdfActivity.BOOKMARK_PAGE` (zero-based).
  Only the label adds one. No bookmark is created.

## Search limits

One worker searches one book at a time. Editing the question, tapping Cancel, replacing a
search or leaving the screen invalidates queued callbacks and interrupts the worker. The
12-second budget is cooperative: a native call, PDF extraction or storage read already in
progress can finish later. Handles are closed on that worker, including on cancellation.
The development build reports a deadline separately from unreadable storage, keeps completed
passages, and excludes hidden panels and search controls such as the Water Treatment home page.

| Stage | Implemented bound and trade-off |
| --- | --- |
| Question | 180 UTF-16 units; at most eight distinct keywords after stop words and glossary lookup. Empty or excessively broad questions get a prompt. |
| Book selection | Up to 32 ZIMs and 12 PDFs, prioritising matching titles and alternating the formats on ties. Other PDF slots sample across the catalogue. A focused search considers only the selected verified book. |
| ZIM | `ZimSearch.find` uses the archive index or title suggestions. Prefer exact topics among up to 12 candidates. Retry the longest term if the full query has no candidates. Inspect up to four entries per archive. `ZimEntryData` checks a 1,048,576-byte limit before copying. Only HTML, XHTML and plain text contribute. Markup extraction skips common non-body sections; dynamic content, embedded PDFs and some HTML entities are unsupported. |
| PDF | `PdfReading.open` and `text` respect extraction permissions. Divide at most 72 pages among the chosen PDFs. Short books are read in full within that budget. For longer books, prioritise matching outline destinations and their following pages (inspect outlines up to 2,048 pages), then sample across the book. No OCR. The reader's mixed PDFBox scratch limits are 4,194,304 bytes in memory and 134,217,728 bytes total; these are configuration limits, not peak process memory measurements. |
| Evidence | Score at most 32,768 UTF-16 units per article/page. All keywords must match whole words in one passage of at most 420 units. Prefer close terms, complete prose and relevant titles; a title alone never qualifies. Keep at most one passage per location, collapse duplicate quotes and retain the top three. Whitespace is normalised. |

The displayed article/page counts describe a **limited search**, not full-library coverage.
Unavailable indexes, extraction errors, unusually long sentences, different word forms and
paraphrases can all cause misses. Even a matching sentence can omit a nearby qualification.

## Reproducible host checks (15 Dec 2026)

From the repository root, with a JDK on `PATH` (bash or zsh):

```sh
out=$(mktemp -d)
javac --release 17 -encoding UTF-8 -d "$out" \
  android/app/src/main/java/cc/esdy/ark/Ask{Evidence,Html,Plan}.java \
  android/app/src/test/java/cc/esdy/ark/AskBenchmark.java
/usr/bin/time -l java -Xms16m -Xmx64m -cp "$out" cc.esdy.ark.AskBenchmark
wc -c "$out"/cc/esdy/ark/Ask{Evidence*,Html,Plan}.class
rm -r "$out"
```

Measured on an Apple M1 (8 CPU cores, 8,589,934,592 bytes RAM from `sysctl`), macOS
27.2.1, arm64 OpenJDK 27.0.1.0.3. The fixture supplies **10 synthetic inputs** (910 UTF-8
content bytes) to the Java planner, HTML extractor and ranker. It checks the exact first
source including entry/page, not just the presence of a keyword. There are 20 questions;
the 2,000 timed searches repeat them 100 times after 20 warm-up rounds.

| Measurement | One host run |
| --- | --- |
| English / Hindi top-1 on answerable questions | 6/7 English, 6/7 Hindi |
| Correct abstentions on unsupported questions | 3/3 English, 3/3 Hindi |
| Misses | Both abstained: “seat of government” for “capital”, and “सूरज की रोशनी से भोजन कैसे बनता है?” for a passage on photosynthesis. |
| Per-question wall time (`System.nanoTime`) | p50 0.057 ms, p95 0.074 ms |
| Peak resident memory (`time -l`) | 107,102,208 bytes, entire JVM including startup/JIT |
| Disk (sum of file lengths) | 18,591 bytes of host class files for the three helpers including the nested hit class. No persistent index or model. |
| CPU / power | 0.83 s user and 0.02 s system for the entire JVM run. No energy meter; watts, joules/query, thermal impact and battery drain are unknown. |

These numbers exclude Android, native index lookup, PDFBox, file I/O and UI rendering.
They are neither end-to-end phone timings nor APK size estimates. The nine
`AskEvidenceTest` JUnit tests also passed on this host.

Separate host smoke checks used existing v1 files whose SHA-256 matched the entries in
[`MANIFEST.tsv`](../android/app/src/test/resources/MANIFEST.tsv). The Java extractor and
ranker selected the definition for `What is asyncio?` from the raw `library/asyncio` HTML
in `devdocs_en_python_2026-10.zim` (direct cluster extraction), and returned page 2 for
`local traditions` across all 16 pages of `en_wtnd_2025_01.pdf` (Poppler `pdftotext`).
These checks do not exercise Android's native search, PDF text order or reader intents.

## Emulator and device checks

In a 3.0 debug run with no default network, both x86_64 emulators opened the two
verified fixtures above through native libzim and Android PDFBox. The first citation
for each question matched the reader intent. These are individual worker timings
and process PSS samples after each query, not benchmarks of real phones or peak PSS.

| Question | First citation | Android 16 (ms / KiB) | Android 14 (ms / KiB) |
|---|---|---:|---:|
| What is asyncio? | `library/asyncio` | 1,310 / 112,256 | 3,920 / 102,776 |
| local traditions | Chapter 1, PDF page 2 | 961 / 116,728 | 3,283 / 108,884 |
| asyncio क्या है? | `library/asyncio` | 816 / 118,200 | 2,641 / 114,632 |

To repeat or extend the checks:

1. In an isolated debug installation, save and verify **DevDocs · Python** and **Where
   There Is No Doctor · Chapter 1** through the ordinary catalogue or an existing signed
   fixture setup. Turn on airplane mode. A standalone debug reader fixture is insufficient:
   an unverified file should never surface in Ask Ark.
2. Ask `What is asyncio?`. Open a cited result and check the article and quote against
   the selected entry. Go back and ask `local traditions`. Open the PDF citation and
   check **page 2**, even after previously leaving the reader on a different page.
3. Switch to Hindi; ask `asyncio क्या है?`. Check the translated controls, original
   English quote and exact article link. Try `zzzznoresult` and `क्या है?` for the
   insufficient-evidence and missing-topic states respectively.
4. Choose one book, then all saved books. On a longer search cancel, edit, resubmit,
   rotate and leave the screen. Old responses must not replace a newer one. Remove or
   invalidate a book before tapping a previous citation; it should not open.
5. For phone measurements, record hardware, OS, exact saved set, elapsed time to visible
   results, peak process PSS and cache growth for cold and warm runs. Compare repeated
   searches with an idle baseline at fixed screen brightness and network state on an
   unplugged physical phone with a power meter or supported energy counters. Emulator
   battery percentages cannot establish phone energy use.

## Optional local inference assessment

The v1 manifest lists the text-only Gemma 4 E4B and 12B Q4_0 GGUF files at
**5,154,941,280** and **6,975,879,296 bytes** respectively, before projectors, runtime
and working memory. The desktop E4B test slowed under memory pressure on an 8 GB M1
([prototype measurements](PROTOTYPE-RESULTS.md)). The desktop executables are not
Android libraries. A phone prototype would need a compatible 64-bit runtime, headroom
for mapped weights, KV cache and scratch buffers, a short context, cancellation and
real sustained memory/thermal tests. File size alone cannot establish device support.

[`manifest/candidates.tsv`](../manifest/candidates.tsv) records Apache-2.0 for these
weight revisions. A future llama.cpp integration (MIT) should check the exact build,
transitive licences and required notices alongside Ark's GPL-3.0-or-later terms.
Book licences and attribution still apply independently; the non-commercial sources
keep Ark free and ad-free. Any future model would require a separate opt-in, verified
local files and evidence checks against the same citations. The current implementation
ships no model or inference runtime and has no cloud fallback.
