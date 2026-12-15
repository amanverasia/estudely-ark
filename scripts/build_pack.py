#!/usr/bin/env python3
"""Assemble an Estudely Ark folder from a spec and a downloads directory.

Usage: python3 -I scripts/build_pack.py [--strict] SPEC.json DOWNLOADS_DIR OUT_DIR

- Hardlinks payload files from DOWNLOADS_DIR (falls back to copying), so building costs no extra disk.
  A shared inode is never written through: duplicate destinations are rejected, a mode change
  copies instead of chmodding the download, and unpacked/generated files are written to a
  temporary file and renamed into place.
- Unpacks runner/reader archives (tar.gz/zip), stripping the archive's top folder.
- Copies src/pack-root launchers and renders START-HERE.html from the template + catalogue.
- Writes MANIFEST.tsv (path, bytes, sha256) for every file. Sign it separately (scripts/sign_manifest.sh).

Refuses to write into an existing OUT_DIR so a build is never mixed with an older one, and refuses
an OUT_DIR that overlaps DOWNLOADS_DIR: the pack hardlinks from the downloads, so a later fetch
into that directory could rewrite inodes the pack shares.
Builds into a staging directory next to OUT_DIR and renames it into place only on
success, so a failed build leaves no partial pack behind and can simply be retried.
"""
import argparse, hashlib, json, os, re, shutil, stat, sys, tarfile, tempfile, zipfile
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from html import escape
from pathlib import Path, PureWindowsPath

REPO = Path(__file__).resolve().parent.parent
PACK_ROOT_SRC = REPO / "src" / "pack-root"
MAPVIEWER_SRC = REPO / "src" / "mapviewer"


def _validate_destination(rel, origin):
    path = PureWindowsPath(rel)
    if not path.parts or path.anchor or ".." in path.parts or any(c in rel for c in "\t\r\n\0"):
        raise SystemExit(f"unsafe destination in spec ({origin}): {rel!r}")


def _claim(dest: Path, claimed):
    """Register dest as written by this build; refuse a second writer before it truncates anything."""
    if any(c in str(dest) for c in "\t\r\n"):
        raise SystemExit(f"invalid manifest path: {str(dest)!r}")
    key = os.path.normpath(str(dest)).casefold()
    if claimed is not None:
        if key in claimed:
            raise SystemExit(f"duplicate destination in pack: {dest} (already written as {claimed[key]})")
        claimed[key] = str(dest)
    if dest.exists() or dest.is_symlink():
        raise SystemExit(f"duplicate destination in pack: {dest} (already exists)")


def _fresh_tmp(dest: Path) -> Path:
    dest.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp = tempfile.mkstemp(prefix=dest.name + ".", suffix=".tmp", dir=str(dest.parent))
    os.close(fd)
    return Path(tmp)


def _discard(tmp: Path):
    try:
        os.unlink(tmp)
    except OSError:
        pass


def _write_stream(stream, dest: Path, mode):
    # Fill a fresh temporary inode and rename it over dest: never truncates dest's inode,
    # so other hardlinks to dest (downloads, prototype copies, an earlier pack file) keep their bytes.
    tmp = _fresh_tmp(dest)
    try:
        with open(tmp, "wb") as o:
            shutil.copyfileobj(stream, o)
        os.chmod(tmp, mode)
        os.replace(tmp, dest)
    except BaseException:
        _discard(tmp)
        raise


def _copy_atomic(src: Path, dest: Path, mode=None):
    if mode is None:
        mode = stat.S_IMODE(src.stat().st_mode)
    with open(src, "rb") as f:
        _write_stream(f, dest, mode)


def _write_bytes_atomic(dest: Path, data: bytes):
    tmp = _fresh_tmp(dest)
    try:
        with open(tmp, "wb") as o:
            o.write(data)
        os.chmod(tmp, 0o644)
        os.replace(tmp, dest)
    except BaseException:
        _discard(tmp)
        raise


def _write_text_atomic(dest: Path, text: str):
    tmp = _fresh_tmp(dest)
    try:
        with open(tmp, "w", encoding="utf-8", newline="\n") as o:
            o.write(text)
        os.chmod(tmp, 0o644)
        os.replace(tmp, dest)
    except BaseException:
        _discard(tmp)
        raise


def place(src: Path, dest: Path, mode=None, claimed=None):
    _claim(dest, claimed)
    desired = None
    if mode is not None:
        desired = mode if isinstance(mode, int) else int(mode, 8)
    src_mode = stat.S_IMODE(src.stat().st_mode)
    dest.parent.mkdir(parents=True, exist_ok=True)
    if desired is None or desired == src_mode:
        tmp = _fresh_tmp(dest)
        try:
            os.unlink(tmp)
            os.link(src, tmp)
            os.replace(tmp, dest)
            return
        except OSError:
            _discard(tmp)
    # A mode change must copy: chmodding a hardlinked dest would chmod the download it shares an inode with.
    _copy_atomic(src, dest, desired if desired is not None else src_mode)


def unpack(archive: Path, dest: Path, only=None, claimed=None):
    if dest.exists() and not dest.is_dir():
        raise SystemExit(f"duplicate destination in pack: {dest} (already exists as a file)")
    dest.mkdir(parents=True, exist_ok=True)
    if archive.name.endswith((".tar.gz", ".tgz")):
        links = []
        unsupported = 0
        with tarfile.open(archive) as t:
            for m in t.getmembers():
                parts = Path(m.name).parts
                if len(parts) < 2 or m.isdir():
                    continue
                rel = Path(*parts[1:])
                if only and rel.name not in only:
                    continue
                if not (m.isfile() or m.issym()):
                    unsupported += 1
                    continue
                if ".." in rel.parts:
                    raise SystemExit(f"unsafe path in {archive}: {m.name}")
                out = dest / rel
                _claim(out, claimed)
                out.parent.mkdir(parents=True, exist_ok=True)
                if m.issym():
                    if os.path.isabs(m.linkname) or ".." in Path(m.linkname).parts:
                        raise SystemExit(f"unsafe symlink in {archive}: {m.name} -> {m.linkname}")
                    links.append((out, m.linkname))
                else:
                    with t.extractfile(m) as f:
                        _write_stream(f, out, 0o755 if m.mode & 0o111 else 0o644)
        if unsupported:
            print(f"{archive}: skipped {unsupported} unsupported tar member(s)", file=sys.stderr)
        # Symlinks become real copies: torrents, USB sticks (FAT/exFAT) and Windows handle them badly.
        for _ in range(5):
            for out, target in list(links):
                real = out.parent / target
                if real.is_file() and not real.is_symlink():
                    _copy_atomic(real, out); links.remove((out, target))
        if links:
            raise SystemExit(f"unresolved symlinks in {archive}: {links}")
    elif archive.name.endswith(".zip"):
        with zipfile.ZipFile(archive) as z:
            for info in z.infolist():
                parts = Path(info.filename).parts
                if info.is_dir() or not parts:
                    continue
                rel = Path(*parts[1:]) if len(parts) > 1 else Path(parts[0])
                if only and rel.name not in only:
                    continue
                if ".." in rel.parts or rel.is_absolute():
                    raise SystemExit(f"unsafe path in {archive}: {info.filename}")
                out = dest / rel
                _claim(out, claimed)
                out.parent.mkdir(parents=True, exist_ok=True)
                mode = info.external_attr >> 16 if info.create_system == 3 else 0
                executable = stat.S_IFMT(mode) in (0, stat.S_IFREG) and mode & 0o111
                with z.open(info) as f:
                    _write_stream(f, out, 0o755 if executable else 0o644)
    else:
        raise SystemExit(f"don't know how to unpack {archive}")


def sha256(p: Path) -> str:
    with open(p, "rb") as f:
        if hasattr(hashlib, "file_digest"):
            return hashlib.file_digest(f, "sha256").hexdigest()
        h = hashlib.sha256()
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def validate_destinations(spec):
    # Reject duplicate or conflicting spec destinations before writing anything: a second
    # entry for one path would otherwise truncate through the first entry's hardlink.
    # Directory targets may be shared by several archives. Claim their individual files at extraction.
    for group in ("dirs", "unpack", "modules"):
        for item in spec.get(group, []):
            _validate_destination(item["dir" if group == "modules" else "dest"], group)
    planned = {}
    for origin, rel in ([("files", f["dest"]) for f in spec.get("files", [])]
                        + [("generated", r) for r in spec.get("generated", {})]):
        _validate_destination(rel, origin)
        key = os.path.normpath(rel).casefold()
        if key in planned:
            raise SystemExit(f"duplicate destination in spec: {rel!r} ({origin}) duplicates {planned[key]!r}")
        planned[key] = rel
    for key, rel in planned.items():
        parts = key.split(os.sep)
        for i in range(1, len(parts)):
            parent = os.sep.join(parts[:i])
            if parent in planned:
                raise SystemExit(f"conflicting destinations in spec: {rel!r} is under {planned[parent]!r}")


def preflight(spec, dl, strict):
    """Check required inputs without extracting or hashing the payload."""
    inputs = [(entry[k], strict or not entry.get("optional")) for group, k in
              (("files", "src"), ("unpack", "archive"), ("dirs", "src")) for entry in spec.get(group, [])]
    if spec.get("map_fonts"):
        inputs.append((spec["map_fonts"], strict))
    if spec.get("places"):
        inputs.extend((spec["places"][k], strict) for k in ("src", "admin1"))
    missing = [(name, required) for name, required in inputs if not (dl / name).exists()]
    print(f"Dry run: {len(inputs)} inputs, {len(missing)} missing; no files assembled or hashed")
    required = [name for name, needed in missing if needed]
    if required:
        raise SystemExit("missing required downloads:\n  " + "\n  ".join(required))


def _assemble(spec, dl, out: Path, strict):
    """Assemble the whole pack into `out`, a staging directory. Returns (manifest rows, skipped)."""
    skipped = []
    claimed = {}
    for f in spec.get("files", []):
        src = dl / f["src"]
        if not src.exists():
            if not strict and f.get("optional"):
                skipped.append(f["src"]); continue
            raise SystemExit(f"missing download: {src}")
        place(src, out / f["dest"], f.get("mode"), claimed)

    for u in spec.get("unpack", []):
        src = dl / u["archive"]
        if not src.exists():
            if not strict and u.get("optional"):
                skipped.append(u["archive"]); continue
            raise SystemExit(f"missing download: {src}")
        unpack(src, out / u["dest"], u.get("only"), claimed)

    for d in spec.get("dirs", []):
        src = dl / d["src"]
        if not src.exists():
            if not strict and d.get("optional"):
                skipped.append(d["src"]); continue
            raise SystemExit(f"missing download: {src}")
        if src.is_dir():
            for p in src.rglob("*"):
                if p.is_file():
                    place(p, out / d["dest"] / p.relative_to(src), claimed=claimed)
        else:
            place(src, out / d["dest"], claimed=claimed)

    for rel, data in spec.get("generated", {}).items():
        dest = out / rel
        _claim(dest, claimed)
        _write_text_atomic(dest, json.dumps(data, indent=1))

    # Map viewer page.
    maps_mod = next((m for m in spec["modules"] if m["id"] == "maps"), None)
    if maps_mod:
        dest = out / maps_mod["dir"] / "Desktop-Map" / "index.html"
        _claim(dest, claimed)
        _copy_atomic(MAPVIEWER_SRC / "index.html", dest)

    # Map fonts: one packed file instead of ~1,000 tiny ones (see scripts/pack_fonts.py).
    if spec.get("map_fonts") and maps_mod:
        fonts_dir = dl / spec["map_fonts"]
        if strict and not fonts_dir.exists():
            raise SystemExit(f"missing download: {fonts_dir}")
        import subprocess
        fonts_dest = out / maps_mod["dir"] / "Desktop-Map" / "fonts"
        # pack_fonts truncates glyphs.bin/.json (and copies loose files) in place; claim them first.
        _claim(fonts_dest / "glyphs.bin", claimed)
        _claim(fonts_dest / "glyphs.json", claimed)
        if fonts_dir.is_dir():
            for entry in sorted(fonts_dir.iterdir()):
                if entry.is_file():
                    _claim(fonts_dest / entry.name, claimed)
        subprocess.run([sys.executable, "-I", str(REPO / "scripts" / "pack_fonts.py"), str(fonts_dir),
                        str(fonts_dest)], check=True)

    # Map place search index (GeoNames), see scripts/make_places.py.
    if spec.get("places") and maps_mod:
        psrc = dl / spec["places"]["src"]
        padm = dl / spec["places"]["admin1"]
        if psrc.exists() and padm.exists():
            import subprocess
            places_dest = out / maps_mod["dir"] / "Desktop-Map" / "places.tsv"
            _claim(places_dest, claimed)
            subprocess.run([sys.executable, "-I", str(REPO / "scripts" / "make_places.py"), str(psrc),
                            str(padm), str(places_dest)], check=True)
        elif strict:
            raise SystemExit(f"missing places download: {psrc} / {padm}")
        else:
            skipped.append(spec["places"]["src"])

    # Launchers and pack-root documents. .command files let macOS users double-click the .sh launchers.
    for src in sorted(PACK_ROOT_SRC.iterdir()):
        if src.name.endswith(".template.html") or src.name.startswith("."):
            continue
        dst = out / src.name
        _claim(dst, claimed)
        if src.suffix in (".bat", ".ps1", ".txt"):
            # Windows line endings: cmd.exe mis-handles labels in LF-only .bat files; Notepad on old Windows needs CRLF.
            _write_bytes_atomic(dst, src.read_bytes().replace(b"\r\n", b"\n").replace(b"\n", b"\r\n"))
        else:
            _copy_atomic(src, dst)
        if src.suffix == ".sh":
            # dst is this build's own copy (never a hardlink), so chmodding it cannot touch pack-root.
            os.chmod(dst, 0o755)
            cmd = out / src.name.replace(".sh", ".command")
            _claim(cmd, claimed)
            _write_text_atomic(cmd, f'#!/bin/sh\nexec "$(dirname "$0")/{src.name}" "$@"\n')
            os.chmod(cmd, 0o755)

    # One inventory supplies the catalogue, module totals, completeness check and manifest.
    # Count each file once even when several catalogue entries refer to the same folder.
    files = {}
    sizes = Counter()
    for path in out.rglob("*"):
        if path.is_symlink() or not path.is_file():
            continue
        size = path.stat().st_size
        files[path] = size
        sizes[path] = size
        for parent in path.parents:
            if parent == out:
                break
            sizes[parent] += size

    # Catalogue: keep only entries whose files are actually present in this build.
    entries = []
    for e in spec["catalogue"]:
        paths = [out / p for p in e["paths"]]
        if not all(p in sizes for p in paths):
            skipped.append("catalogue: " + e["title"]); continue
        total = sum(sizes[p] for p in paths)
        entries.append({k: e[k] for k in ("module", "title", "description", "topics", "open")} | {"bytes": total})
    mods = [{"id": m["id"], "title": m["title"], "bytes": sizes[out / m["dir"]]} for m in spec["modules"]]
    tpl = (PACK_ROOT_SRC / "START-HERE.template.html").read_text(encoding="utf-8")
    # Substitute once so literal placeholder names in the data survive unchanged.
    values = {
        "__CATALOGUE__": json.dumps(entries, ensure_ascii=False).replace("</", "<\\/"),
        "__MODULES__": json.dumps(mods).replace("</", "<\\/"),
        "__RELEASE__": escape(spec["release"]),
    }
    html = re.sub("|".join(values), lambda match: values[match[0]], tpl)
    start_here = out / "START-HERE.html"
    _claim(start_here, claimed)
    _write_text_atomic(start_here, html)
    files[start_here] = start_here.stat().st_size

    modules = spec.get("modules", [])
    empty_modules = [m["dir"] for m in modules if out / m["dir"] not in sizes]
    present_modules = len(modules) - len(empty_modules)
    expected_cat = spec.get("expected", {}).get("catalogue", len(spec["catalogue"]))
    print(f"completeness: {present_modules}/{len(modules)} modules, {len(entries)}/{expected_cat} catalogue entries, {len(skipped)} skipped")
    if strict:
        problems = []
        if skipped:
            problems.append("skipped entries: " + ", ".join(skipped))
        if len(entries) != expected_cat:
            problems.append(f"catalogue entries {len(entries)} != expected {expected_cat}")
        if empty_modules:
            problems.append("empty modules: " + ", ".join(empty_modules))
        if problems:
            raise SystemExit("REFUSED strict pack build:\n  " + "\n  ".join(problems))

    # Manifest of every file (excluding the manifest and its signature).
    def manifest_row(path):
        return f"{path.relative_to(out).as_posix()}\t{files[path]}\t{sha256(path)}"

    # map preserves sorted order independent of which disk read finishes first.
    with ThreadPoolExecutor(max_workers=min(4, os.cpu_count() or 1)) as pool:
        rows = list(pool.map(manifest_row, sorted(files)))
    _claim(out / "MANIFEST.tsv", claimed)
    manifest_tmp = out / "MANIFEST.tsv.tmp"
    _claim(manifest_tmp, claimed)
    manifest_tmp.write_text("# path\tbytes\tsha256\n" + "\n".join(rows) + "\n", encoding="utf-8", newline="\n")
    os.replace(manifest_tmp, out / "MANIFEST.tsv")

    return rows, skipped


def main():
    ap = argparse.ArgumentParser(description="Assemble an Estudely Ark folder from a spec and downloads dir.")
    ap.add_argument("spec", help="Spec JSON path")
    ap.add_argument("dl", help="Downloads directory")
    ap.add_argument("out", help="Output pack directory (must not exist)")
    ap.add_argument("--dry-run", action="store_true", help="Validate destinations and check input presence without creating a pack")
    ap.add_argument("--strict", action="store_true", help="Refuse if any file, module, or catalogue entry is missing/skipped")
    args = ap.parse_args()
    spec_path, dl, out = Path(args.spec), Path(args.dl), Path(args.out)
    spec = json.loads(spec_path.read_text(encoding="utf-8"))
    strict = args.strict or bool(spec.get("strict"))
    # A pack must not live inside the downloads it hardlinks from (or contain them):
    # a later fetch into that directory could rewrite inodes the signed pack shares.
    out_res, dl_res = out.resolve(), dl.resolve()
    if os.path.commonpath([str(out_res), str(dl_res)]) in (str(out_res), str(dl_res)):
        raise SystemExit(f"REFUSED: OUT_DIR ({out}) and DOWNLOADS_DIR ({dl}) overlap;"
                         " build into a separate directory outside the downloads")
    # lexists also catches a dangling symlink. Never touch an existing OUT_DIR:
    # it may be a completed or signed pack, and a build must never overwrite one.
    if os.path.lexists(out):
        if (out / "MANIFEST.tsv").is_file() or (out / "MANIFEST.tsv.sig").exists():
            raise SystemExit(f"{out} already exists and looks like a completed pack; "
                             "refusing to overwrite it - remove it or choose another OUT_DIR")
        raise SystemExit(f"{out} already exists and has no MANIFEST.tsv, so it does not look "
                         "like a completed pack; refusing to touch it - remove it or choose another OUT_DIR")
    validate_destinations(spec)
    if args.dry_run:
        preflight(spec, dl, strict)
        return
    # Stage next to OUT_DIR so the final rename is on the same filesystem (atomic)
    # and hardlinks from the downloads dir keep working. A failed build removes
    # the staging dir, leaving no partial pack to block the retry.
    out.parent.mkdir(parents=True, exist_ok=True)
    staging = Path(tempfile.mkdtemp(prefix=f".{out.name or 'pack'}.tmp-", dir=str(out.parent)))
    try:
        rows, skipped = _assemble(spec, dl, staging, strict)
        if os.path.lexists(out):
            raise SystemExit(f"{out} already exists; refusing to overwrite it - "
                             "remove it or choose another OUT_DIR")
        # mkdtemp creates the dir mode 0o700; give the pack root the mode a plain
        # mkdir would have created instead.
        umask = os.umask(0); os.umask(umask)
        os.chmod(staging, 0o777 & ~umask)
        os.rename(staging, out)
    except BaseException:
        shutil.rmtree(staging, ignore_errors=True)
        raise
    total = sum(int(r.split("\t")[1]) for r in rows)
    print(f"built {out}: {len(rows)} files, {total} bytes ({total/1e9:.2f} GB)")
    for s in skipped:
        print("  skipped (not downloaded):", s)


if __name__ == "__main__":
    main()
