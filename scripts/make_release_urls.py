#!/usr/bin/env python3
"""Write an aria2c input file for every v1 release download (tiers core, extra, ai).

Usage: python3 -I scripts/make_release_urls.py [--dry-run] OUT_FILE
Each entry gets out= (path under the downloads dir) and, where
upstream publishes one, checksum=sha-256=... so aria2 refuses corrupt files.
Also writes OUT_FILE.sizes.tsv (relpath, expected bytes or empty, sha256 or empty) for skip-filter verification.
Kiwix URLs are resolved to a mirror (needs curl and network).
Protomaps India is not here: it is cut with `pmtiles extract` (see scripts/fetch_release.sh).
"""
import argparse, csv, json, os, re, subprocess, sys, time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from urllib.parse import quote, urlsplit


def resolve(url):
    """aria2 gets Metalink instead of data from download.kiwix.org."""
    r = subprocess.run(["curl", "-fsSIL", "--connect-timeout", "5", "--max-time", "20",
                        "-o", os.devnull, "-w", "%{url_effective}", "--", url], capture_output=True, text=True)
    target = r.stdout.strip()
    if r.returncode or not mirror_url(target):
        sys.exit(f"cannot resolve a download mirror for {url}: {r.stderr.strip() or target}")
    return target


def mirror_url(url):
    if not isinstance(url, str) or any(c.isspace() for c in url):
        return False
    parsed = urlsplit(url)
    return parsed.scheme in ("http", "https") and parsed.hostname and parsed.hostname != "download.kiwix.org"


def mirrors_for(entries, cache):
    urls = sorted({url for _, url, _, _ in entries if urlsplit(url).hostname == "download.kiwix.org"})
    previous = {}
    try:
        if 0 <= time.time() - cache.stat().st_mtime < 6 * 3600:
            data = json.loads(cache.read_text(encoding="utf-8"))
            if isinstance(data, dict):
                previous = {url: data[url] for url in urls if mirror_url(data.get(url))}
    except (OSError, ValueError):
        pass
    needed = [url for url in urls if url not in previous]
    if needed:
        with ThreadPoolExecutor(max_workers=6) as pool:
            previous.update(zip(needed, pool.map(resolve, needed)))
        # Do not save links containing short-lived tokens or credentials.
        reusable = {url: target for url, target in previous.items()
                    if not urlsplit(target).query and not urlsplit(target).username}
        cache.write_text(json.dumps(reusable, indent=2) + "\n", encoding="utf-8")
    return previous

REPO = Path(__file__).resolve().parents[1]

ap = argparse.ArgumentParser(description="Generate aria2 release downloads and a companion sizes TSV.")
ap.add_argument("out", help="Output file for aria2")
ap.add_argument("--dry-run", action="store_true", help="Validate inputs and print totals without network or writes")
args = ap.parse_args()
out_path = args.out
entries = []  # (relpath, url, sha256 or "", bytes or "")

zim_sha = {}
with open(REPO / "research/zim_sizes.tsv", encoding="utf-8") as sizes:
    for number, line in enumerate(sizes, 1):
        if not line.strip():
            continue
        fields = line.rstrip("\n").split("\t")
        if len(fields) < 3 or not fields[1].isdigit() or not re.fullmatch(r"[a-fA-F0-9]{64}", fields[2]):
            sys.exit(f"research/zim_sizes.tsv:{number}: expected path, bytes and SHA-256")
        path, size, sha = fields[:3]
        zim_sha[Path(path).name] = (sha, size)

with open(REPO / "manifest/candidates.tsv", encoding="utf-8") as candidates:
    rows = list(csv.DictReader(candidates, delimiter="\t"))
for r in rows:
    if any(r.get(key) is None for key in ("tier", "id", "source_url", "filename", "bytes", "sha256", "version")):
        sys.exit(f"manifest/candidates.tsv: missing columns for {r.get('id')!r}")
    if r["tier"] == "alt":
        print(f"Skipping alt candidate {r['id']} (excluded from the release)", file=sys.stderr)
        continue
    if r["tier"] not in ("core", "extra", "ai"):
        sys.exit(f"manifest/candidates.tsv: unknown tier {r['tier']!r} for {r['id']}")
    url, i, name = r["source_url"], r["id"], r["filename"]
    if not i or not url or (not name and i not in ("organicmaps_india", "hesperian_en_all")):
        sys.exit(f"manifest/candidates.tsv: missing id, source URL or filename for {i!r}")
    if name.endswith(".zim"):
        if name not in zim_sha:
            sys.exit(f"research/zim_sizes.tsv: missing checksum for {name}")
        s, b = zim_sha[name]
        if (r["sha256"] and r["sha256"] != s) or (r["bytes"] and r["bytes"] != b):
            sys.exit(f"manifest/candidates.tsv: size or checksum disagrees with research/zim_sizes.tsv for {name}")
        entries.append((f"zim/{name}", url, s, b))
    elif i.startswith(("kiwix_", "miniserve_", "llamacpp_", "gemma4_")):
        sub = "readers" if i.startswith(("kiwix_", "miniserve_")) else "ai"
        entries.append((f"{sub}/{name}", url, r["sha256"], r["bytes"]))
    elif i.startswith("openstax_"):
        entries.append((f"openstax/{name}", url, r["sha256"], r["bytes"]))
    elif i == "organicmaps_apk":
        entries.append((f"maps/{name}", url, r["sha256"], r["bytes"]))
    elif i == "organicmaps_india":
        OM_VER = r["version"]
        if not OM_VER.isdigit():
            sys.exit("manifest/candidates.tsv: expected numeric Organic Maps data version")
        index_path = REPO / f"research/om_countries_{OM_VER}.json"
        with open(index_path, encoding="utf-8") as index_file:
            om_countries = json.load(index_file)
        if OM_VER != str(om_countries["v"]):
            sys.exit(f"{index_path}: expected Organic Maps data version {OM_VER}, found {om_countries['v']}.")
        def walk(n, ind=False):
            ind = ind or n.get("id") == "India"
            for c in n.get("g", []):
                yield from walk(c, ind)
            if "g" not in n and ind:
                yield n
        for n in walk(om_countries):
            entries.append((f"maps/{OM_VER}/{n['id']}.mwm", f"https://cdn.organicmaps.app/maps/{OM_VER}/{quote(n['id'], safe='')}.mwm", "", str(n["s"])))
        for w in ("World", "WorldCoasts"):
            entries.append((f"maps/{OM_VER}/{w}.mwm", f"https://cdn.organicmaps.app/maps/{OM_VER}/{w}.mwm", "", ""))
    elif i == "hesperian_en_all":
        # Apache ETag size estimates, cross-checked against the shipped PDFs in CI.
        with open(REPO / "research/hesperian_sizes.tsv", encoding="utf-8") as estimates:
            by_url = dict(csv.reader(estimates, delimiter="\t"))
        with open(REPO / "manifest/hesperian.tsv", encoding="utf-8") as chapters:
            for chapter in csv.DictReader(chapters, delimiter="\t"):
                if not all(chapter.get(k) for k in ("book", "filename", "source_url")):
                    sys.exit(f"manifest/hesperian.tsv: incomplete chapter {chapter!r}")
                relpath = f"hesperian/{chapter['book']}/{chapter['filename']}"
                estimate = by_url.get(chapter["source_url"], "")
                if not estimate.isdigit() or int(estimate) <= 0:
                    sys.exit(f"research/hesperian_sizes.tsv: missing size for {relpath}")
                entries.append((relpath, chapter["source_url"], "", estimate))
    elif i == "protomaps_india_z14":
        continue  # Extracted separately by fetch_release.sh.
    else:
        sys.exit(f"manifest/candidates.tsv: no download rule for {i!r} ({name})")

entries = list(dict.fromkeys(entries))
if len({rel for rel, *_ in entries}) != len(entries):
    sys.exit("conflicting downloads for the same output path")
if args.dry_run:
    known = [int(size) for _, _, _, size in entries if size]
    print(f"Dry run: {len(entries)} downloads; {len(known)} recorded sizes and ETag estimates total "
          f"{sum(known):,} bytes. Map extraction, viewer assets and GeoNames are separate.")
    sys.exit(0)
mirrors = mirrors_for(entries, Path(out_path + ".mirrors.json"))
with open(out_path, "w", encoding="utf-8") as f, open(out_path + ".sizes.tsv", "w", encoding="utf-8") as g:
    for rel, url, sha, b in entries:
        f.write(f"{mirrors.get(url, url)}\n  out={rel}\n")
        if sha:
            f.write(f"  checksum=sha-256={sha}\n")
        g.write(f"{rel}\t{b}\t{sha}\n")
print(f"{len(entries)} downloads -> {out_path}")
