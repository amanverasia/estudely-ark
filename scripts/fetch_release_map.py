#!/usr/bin/env python3
"""Extract the desktop map, build the GeoNames index, and record their provenance."""
import argparse
import fcntl
import hashlib
import json
import os
import platform
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile
import zipfile
from datetime import datetime, timezone
from pathlib import Path

PMTILES_VERSION = "v1.31.2"
PMTILES_RELEASE = f"https://github.com/protomaps/go-pmtiles/releases/download/{PMTILES_VERSION}"
# Archive SHA-256 from the GitHub release assets, followed by the extracted binary SHA-256.
PMTILES_ASSETS = {
    ("Darwin", "arm64"): (
        "go-pmtiles-1.31.2_Darwin_arm64.zip",
        "40528f7f616fcbf91207cd48c8fc023d213f6d86c0cbf1f748732803d1880f3d",
        "9037562a73ae619c67976d50a892566caf72c0323b55e1c3e10598897f35313a",
    ),
    ("Darwin", "x86_64"): (
        "go-pmtiles-1.31.2_Darwin_x86_64.zip",
        "1f0dc02eee6c58312dd6c509faee1b5c32f0596568af1bf51f1b034e7a88a65b",
        "a6aee5d2fe48af406382cb35b67d42760371c6701730398a282348dfe115f323",
    ),
    ("Linux", "aarch64"): (
        "go-pmtiles_1.31.2_Linux_arm64.tar.gz",
        "f8bd47e7ea866863489cad588fbaf2f31f42e5821f7a03f009b3769f05801cb1",
        "8cd0affde1ba5380b7cea6de0f94c674f88e4f586c77ae5820ea9652862691f4",
    ),
    ("Linux", "x86_64"): (
        "go-pmtiles_1.31.2_Linux_x86_64.tar.gz",
        "3ed7dbf4ec2e6dfe5e25b6f70d1ffc932729f93c86db353bf514dd71010a312f",
        "a7e9ae10184d109c83f456ccdf6df4f3e2a64ba6cf69d9ed0f9f1840305055c1",
    ),
}

BUILDS_URL = "https://build-metadata.protomaps.dev/builds.json"
PLANET_BASE = "https://build.protomaps.com/"
BBOX = [68.0, 6.5, 97.5, 37.1]
MAX_ZOOM = 14
TILES = "maps/india-z14.pmtiles"
PLACES = "geonames/places.tsv"
INDIA_ZIP = "geonames/IN.zip"
INDIA_TXT = "geonames/IN.txt"
ADMIN1 = "geonames/admin1CodesASCII.txt"
GEONAMES_BASE = "https://download.geonames.org/export/dump/"
GEONAMES_URLS = {rel: GEONAMES_BASE + Path(rel).name for rel in (INDIA_ZIP, ADMIN1)}
RECORD = "map-release-record.json"


def file_info(path):
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1 << 20), b""):
            digest.update(chunk)
        return {"size_bytes": source.tell(), "sha256": digest.hexdigest()}


def matches(path, info):
    return path.is_file() and file_info(path) == info


def verify_sha256(path, expected):
    actual = file_info(path)["sha256"]
    if actual != expected:
        raise ValueError(f"CHECKSUM MISMATCH {path.name} (got {actual}, expected {expected})")


def download(url, path):
    subprocess.run(["curl", "-fsSL", "--retry", "3", "-o", str(path), url], check=True)


def prepare_pmtiles(stage, override):
    system = platform.system()
    machine = platform.machine()
    if (system, machine) not in PMTILES_ASSETS:
        raise ValueError(f"no pinned pmtiles release asset for {system} {machine}")
    asset, archive_sha, binary_sha = PMTILES_ASSETS[system, machine]
    url = f"{PMTILES_RELEASE}/{asset}"
    binary = stage / "pmtiles"
    if override:
        shutil.copyfile(override, binary)
    else:
        archive = stage / asset
        download(url, archive)
        verify_sha256(archive, archive_sha)
        if asset.endswith(".zip"):
            with zipfile.ZipFile(archive) as package, package.open("pmtiles") as source:
                with binary.open("wb") as dest:
                    shutil.copyfileobj(source, dest)
        else:
            with tarfile.open(archive, "r:gz") as package, package.extractfile("pmtiles") as source:
                with binary.open("wb") as dest:
                    shutil.copyfileobj(source, dest)
    verify_sha256(binary, binary_sha)
    binary.chmod(0o755)
    return binary, {"version": PMTILES_VERSION, "asset_url": url, "binary_sha256": binary_sha}


def latest_planet_url():
    data = subprocess.check_output(["curl", "-fsSL", "--retry", "3", BUILDS_URL])
    keys = [row["key"] for row in json.loads(data) if re.fullmatch(r"\d{8}\.pmtiles", row["key"])]
    if not keys:
        raise ValueError("Protomaps did not list a dated planet build")
    return PLANET_BASE + max(keys)


def extract_map(downloads, stage, data, requested_url, override):
    cli = data.get("pmtiles_cli", {})
    recorded_url = data.get("planet_url")
    pinned_binary = any(
        cli.get("asset_url") == f"{PMTILES_RELEASE}/{asset}" and cli.get("binary_sha256") == binary_sha
        for asset, _, binary_sha in PMTILES_ASSETS.values()
    )
    if (recorded_url and requested_url in ("latest", recorded_url) and data.get("bbox") == BBOX
            and data.get("max_zoom") == MAX_ZOOM and cli.get("version") == PMTILES_VERSION
            and pinned_binary and matches(downloads / TILES, data.get("files", {}).get(TILES))):
        if override:
            prepare_pmtiles(stage, override)
        return data

    binary, cli = prepare_pmtiles(stage, override)
    url = (recorded_url or latest_planet_url()) if requested_url == "latest" else requested_url
    target = stage / TILES
    bounds = ",".join(map(str, BBOX))
    subprocess.run([str(binary), "extract", url, str(target), f"--bbox={bounds}",
                    f"--maxzoom={MAX_ZOOM}", "--download-threads=4"], check=True)
    output = file_info(target)
    if not output["size_bytes"]:
        raise ValueError("pmtiles extract produced an empty map")
    return {"pmtiles_cli": cli, "planet_url": url, "bbox": BBOX, "max_zoom": MAX_ZOOM,
            "files": {TILES: output}}


def build_places(downloads, stage, snapshot):
    sources = (INDIA_ZIP, INDIA_TXT, ADMIN1)
    previous_files = snapshot.get("files", {})
    if (snapshot.get("downloaded_on_utc") and snapshot.get("urls") == GEONAMES_URLS
            and all(matches(downloads / rel, previous_files.get(rel)) for rel in sources)):
        root = downloads
        date = snapshot["downloaded_on_utc"]
        files = {rel: previous_files[rel] for rel in sources}
    else:
        root = stage
        for rel, url in GEONAMES_URLS.items():
            download(url, root / rel)
        with zipfile.ZipFile(root / INDIA_ZIP) as archive, archive.open("IN.txt") as source:
            with (root / INDIA_TXT).open("wb") as dest:
                shutil.copyfileobj(source, dest)
        date = datetime.now(timezone.utc).date().isoformat()

        files = {rel: file_info(root / rel) for rel in sources}
        if any(not info["size_bytes"] for info in files.values()):
            raise ValueError("a GeoNames input is empty")
    subprocess.run([sys.executable, "-I", str(Path(__file__).with_name("make_places.py")),
                    str(root / INDIA_TXT), str(root / ADMIN1), str(stage / PLACES)], check=True)
    files[PLACES] = file_info(stage / PLACES)
    return {"downloaded_on_utc": date, "urls": GEONAMES_URLS, "files": files}


def fetch(downloads):
    record = downloads / RECORD
    try:
        previous = json.loads(record.read_text(encoding="utf-8"))
    except (FileNotFoundError, json.JSONDecodeError):
        previous = {}

    requested_url = os.environ.get("PROTOMAPS_URL") or "latest"
    override = os.environ.get("PMTILES")
    with tempfile.TemporaryDirectory(prefix=".release-map-", dir=downloads) as tempdir:
        stage = Path(tempdir)
        for folder in ("geonames", "maps"):
            (stage / folder).mkdir()
            (downloads / folder).mkdir(exist_ok=True)
        data = {"map": extract_map(downloads, stage, previous.get("map", {}), requested_url, override),
                "geonames": build_places(downloads, stage, previous.get("geonames", {}))}
        (stage / RECORD).write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")
        for rel in (TILES, INDIA_ZIP, INDIA_TXT, ADMIN1, PLACES, RECORD):
            path = stage / rel
            if path.exists():
                path.replace(downloads / rel)
    print(f"Desktop map release record -> {record}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("downloads", type=Path, help="Release downloads directory")
    parser.add_argument("--dry-run", action="store_true", help="Show the inputs and outputs without contacting upstream")
    args = parser.parse_args()
    downloads = args.downloads.resolve()
    if args.dry_run:
        print(f"Dry run: PMTiles {PMTILES_VERSION}, zoom {MAX_ZOOM}, bounds {BBOX} -> {downloads / TILES}")
        print(f"GeoNames: {', '.join(GEONAMES_URLS.values())} -> {downloads / PLACES}")
        print(f"Release record: {downloads / RECORD}")
        sys.exit(0)
    try:
        with (downloads / ".release-map.lock").open("a") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            fetch(downloads)
    except (OSError, ValueError, subprocess.CalledProcessError, zipfile.BadZipFile, tarfile.TarError) as error:
        sys.exit(f"Desktop map fetch failed: {error}")
