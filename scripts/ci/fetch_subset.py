"""Fetch a verified partial release into DEST for the Windows and Linux pack tests."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import csv
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

MANIFEST = Path(__file__).resolve().parents[2] / "manifest"
# Only downloads without upstream checksums in the manifest need separate pins.
PINS = {
    "kiwix-tools_win-x86_64-3.8.1.zip": "fcd01ed2b93e9a68632c7863c83b9f66bf64406a66357be1df7b8b75596f3e45",
    "kiwix-tools_linux-x86_64-3.8.1.tar.gz": "46557f9a3c3eaada2556a957cf5bc662c07dc6286e8924e04fa3a173f83ff6dd",
    "llama-b12379-bin-win-cpu-x64.zip": "33e71d3bba9df57308535c4e607b591c29c957d03b8de1064f390bc5b576e4d9",
    "llama-b12379-bin-win-cpu-arm64.zip": "ce9824cb56f589df243a7b9ac210d8257614edc00934dadf2bdd8094ceea5771",
    "llama-b12379-bin-ubuntu-x64.tar.gz": "5705e298c971114d9787496f8816bbbb79cfae5eb0fea661858de301141863bc",
    "en_wtnd_2025_fm.pdf": "2891c43fa195d7a8f8a3e17a6848b06ac2e062cb5b84a686018d3be7ab73be75",
    "en_wtnd_2025_01.pdf": "4b38841b7abc3a7f773ac36b8e017df70728bdba64d2586801c819e5f65ad69f",
    "en_wtnd_2025_02.pdf": "c1ac4a7b6588900b2c7b1e3458fde293471a510ca8109c1cb6f60bfdead7df5a",
}


def selected(ai):
    prefixes = {
        "zimgit-water_en_": "zim", "devdocs_en_python_": "zim",
        "kiwix_kiwix-tools_linux-x86_64-": "readers", "kiwix_kiwix-tools_win-x86_64-": "readers",
        "miniserve_linux-x64": "readers", "miniserve_windows-x64": "readers",
    }
    if ai:
        prefixes.update(dict.fromkeys(("llamacpp_ubuntu-x64", "llamacpp_win-cpu-x64",
                                       "llamacpp_win-cpu-arm64", "gemma4_e4b_q4_0"), "ai"))
    with (MANIFEST / "candidates.tsv").open(encoding="utf-8") as f:
        rows = list(csv.DictReader(f, delimiter="\t"))
    for prefix, folder in prefixes.items():
        matches = [r for r in rows if r["id"].startswith(prefix) and r["tier"] != "alt"]
        if len(matches) != 1:
            raise SystemExit(f"Expected one release candidate for {prefix}, found {len(matches)}")
        row = matches[0]
        name = row["filename"]
        url = row["source_url"].replace("https://download.kiwix.org/", "https://mirrors.dotsrc.org/kiwix/")
        yield f"{folder}/{name}", url, row["sha256"] or PINS.get(name, "")
    with (MANIFEST / "hesperian.tsv").open(encoding="utf-8") as f:
        chapters = {r["filename"]: r for r in csv.DictReader(f, delimiter="\t")}
    for name, digest in PINS.items():
        if name.endswith(".pdf"):
            chapter = chapters[name]
            yield f"hesperian/{chapter['book']}/{name}", chapter["source_url"], digest


def matches(path, digest):
    if path.is_symlink() or not path.is_file():
        return False
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest() == digest


def fetch(entry, cache, dest):
    rel, url, digest = entry
    cached = cache / rel
    if not matches(cached, digest):
        cached.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=cached.parent) as tmp:
            part = Path(tmp) / "download"
            subprocess.run(["curl", "-fsSL", "--retry", "5", "--retry-delay", "5",
                            "--connect-timeout", "15", "-o", part, "--", url], check=True)
            if not matches(part, digest):
                raise ValueError(f"CHECKSUM MISMATCH {rel}")
            part.replace(cached)
    if dest != cache:
        target = dest / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=target.parent) as tmp:
            staged = Path(tmp) / "verified"
            try:
                os.link(cached, staged)
            except OSError:
                shutil.copyfile(cached, staged)
            staged.replace(target)
    print(f"verified {rel}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("dest", type=Path)
    parser.add_argument("--no-ai", action="store_true", help="Skip the model and its CPU runners")
    parser.add_argument("--dry-run", action="store_true", help="Print selected files without downloading")
    args = parser.parse_args()
    entries = list(selected(not args.no_ai))
    for rel, url, digest in entries:
        if rel != Path(rel).as_posix() or ".." in Path(rel).parts or "\\" in rel:
            parser.error(f"invalid path: {rel}")
        if not re.fullmatch(r"[0-9a-f]{64}", digest) or not url.startswith("https://"):
            parser.error(f"missing download pin or HTTPS URL for {rel}")
        if args.dry_run:
            print(rel)
    if not args.dry_run:
        cache = Path(os.environ.get("CI_DOWNLOAD_CACHE", args.dest))
        with ThreadPoolExecutor(max_workers=4) as pool:
            list(pool.map(lambda entry: fetch(entry, cache, args.dest), entries))


if __name__ == "__main__":
    main()
