#!/usr/bin/env python3
"""Check the published v1.0 size tables against the recorded manifests."""

import csv
import re
from collections import Counter
from decimal import Decimal
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CORE = (
    ("01 General Knowledge", "01-General-Knowledge", "Encyclopedia", "General knowledge"),
    ("02 Health & Sanitation", "02-Health-and-Sanitation", "Health", "Health and sanitation"),
    ("03 Food & Growing", "03-Food-and-Growing", "Food &amp; growing", "Food and growing"),
    ("04 Repair & Practical", "04-Repair-and-Practical-Skills", "Repair &amp; skills", "Repair and practical skills"),
    ("05 Maps (combined)", "05-Maps", "Maps of India", "Maps"),
    ("06 Education & Books", "06-Education-and-Books", "Education", "Education"),
    ("07 Computing", "07-Computing-and-Documentation", "Computing", "Computing"),
)


def decimal_gb(size, places):
    return f"{Decimal(size) / 10**9:.{places}f}"


def gb(size, places=2):
    return f"{decimal_gb(size, places)} GB"


def main():
    manifest = ROOT / "android/app/src/test/resources/MANIFEST.tsv"
    sizes = Counter()
    for line in manifest.read_text(encoding="utf-8").splitlines():
        if line.startswith("#"):
            continue
        path, size, _ = line.split("\t")
        parts = path.split("/")
        sizes[""] += int(size)
        for depth in range(1, len(parts)):
            sizes["/".join(parts[:depth])] += int(size)
        if len(parts) == 1:
            sizes["root files"] += int(size)

    readers = sizes["Shared-Readers"]
    core = sizes["Core"] + readers + sizes["root files"]
    runner = sizes["AI/Runner-and-Instructions"]
    e4b = sizes["AI/Gemma-4-E4B"]
    large = sizes["AI/Gemma-4-12B"]
    ifixit = sizes["Extras/iFixit"]
    energypedia = sizes["Extras/Energypedia"]

    scope = (ROOT / "docs/SCOPE.md").read_text(encoding="utf-8")
    site = (ROOT / "site/public/index.html").read_text(encoding="utf-8")
    errors = []

    def expect(source, content, fragment):
        if fragment not in content:
            errors.append(f"{source}: expected {fragment}")

    def scope_row(label, size):
        row = re.search(rf"^\| (?:\*\*)?{re.escape(label)}(?:\*\*)? \|.*$", scope, re.M)
        displayed = "<0.01 GB" if size < 10**7 else gb(size)
        cells = [cell.strip().strip("*") for cell in row[0].split("|")] if row else []
        if cells[-3:-1] != [f"{size:,}", displayed]:
            errors.append(f"docs/SCOPE.md: {label} should show {size:,} bytes and {displayed}")

    for label, size in (
        ("05 Maps (phone)", sizes["Core/05-Maps/Android-Organic-Maps"]),
        ("05 Maps (desktop)", sizes["Core/05-Maps/Desktop-Map"]),
        ("Pack-root files listed in the manifest", sizes["root files"]),
        ("Shipped core total", core),
        ("AI runner (unpacked llama.cpp builds and instructions)", runner),
        ("Gemma 4 E4B + image/audio projector", e4b),
        ("Gemma 4 12B + image/audio projector", large),
        ("Extras: iFixit", ifixit),
        ("Extras: Energypedia", energypedia),
        ("Core and both AI models with runner", core + sizes["AI"]),
        ("All manifest-listed files, including both Extras", sizes[""]),
    ):
        scope_row(label, size)

    subjects = [(label, sizes[f"Core/{path}"], toc, site_label) for label, path, toc, site_label in CORE]
    subjects.append(("Shared-Readers", readers, "Readers", "Reader programs"))
    for label, size, toc, site_label in subjects:
        scope_row(label, size)
        expect("site contents", site, f"<span>{toc}</span><i></i><span>{gb(size, 1)}</span>")
        expect("site modules", site, f'<b>{site_label}</b><span class="size">{gb(size, 1)}</span>')

    expect("site core total", site, f"v1 core · {gb(core, 1)} together")
    expect("site full size", site, f"{gb(sizes[''], 0)} in all")
    ai_choices = f"{decimal_gb(e4b + runner, 1)} or {gb(large + runner, 1)}"
    expect("site AI choices", site, f'<b>AI assistant</b><span class="size">{ai_choices}</span>')
    expect("site AI runner", site, f"include the {gb(runner, 1)} runner")
    expect("site Extras", site, f'<b>Extras</b><span class="size">{gb(ifixit + energypedia, 1)}</span>')
    expect("site Extras breakdown", site, f"iFixit repair guides ({gb(ifixit, 1)}), Energypedia ({gb(energypedia, 1)})")

    candidates = Counter()
    with (ROOT / "manifest/candidates.tsv").open(encoding="utf-8", newline="") as stream:
        for row in csv.DictReader(stream, delimiter="\t"):
            if row["bytes"]:
                candidates[row["tier"]] += int(row["bytes"])

    for tier, total in (
        ("core", candidates["core"]),
        ("core + ai", candidates["core"] + candidates["ai"]),
        ("core + ai + extra", candidates["core"] + candidates["ai"] + candidates["extra"]),
    ):
        expect(f"candidate {tier} total in docs/SCOPE.md", scope, f"{total:,} bytes ({gb(total)})")

    if errors:
        raise SystemExit("\n".join(errors))
    print("Published v1 manifest-listed sizes and candidate totals match the recorded manifests.")


if __name__ == "__main__":
    main()
