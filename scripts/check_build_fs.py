#!/usr/bin/env python3
"""Preflight check: can build_pack.py build safely into OUT_DIR from DOWNLOADS_DIR?

  python3 -I scripts/check_build_fs.py [--allow-copy-fallback] DOWNLOADS_DIR OUT_DIR

build_pack.py hardlinks each download into the pack and, when a hardlink fails,
silently falls back to copying. On exFAT (or any filesystem without hardlinks,
or when downloads and output are on different devices) that costs a full copy of
the pack (~32 GB), loses executable bits on launchers and reader binaries, and
invites macOS `._*` sidecar files into MANIFEST.tsv. This probe creates small
temporary files in each location, tests hardlinks (within each directory and
from downloads to the output folder), executable-bit preservation, device
identity and case sensitivity, reports where symlinked paths really live, and
removes its probes afterwards. It refuses (exit 1) when a release build would
land on an unsafe filesystem; --allow-copy-fallback downgrades refusals to
warnings for small non-release test builds only.

OUT_DIR is the not-yet-created pack folder: build_pack.py refuses to overwrite
an existing one, and a symlink there (even a dangling one) is never safe.
DOWNLOADS_DIR may not exist yet (fetch_release.sh creates it); its nearest
existing parent is probed instead. See docs/publishing/EXFAT-EXTERNAL-DISK.md.
"""
import argparse
import os
import stat
import subprocess
import sys
import tempfile
from pathlib import Path

ok_lines = []
warnings = []
refusals = []
probes = []  # every temp path created, for cleanup in finally


def looks_like_fat(name):
    low = name.strip().lower()
    return "exfat" in low or low.startswith("fat") or low in ("vfat", "ms-dos fs", "msdosfs")


def filesystem_type(path):
    """Best-effort filesystem name for path, or None when the OS does not say."""
    try:
        if sys.platform == "darwin":
            import plistlib

            out = subprocess.run(
                ["diskutil", "info", "-plist", str(path)],
                capture_output=True, timeout=15, check=False,
            ).stdout
            info = plistlib.loads(out)
            for key in ("FileSystemPersonality", "FileSystemType"):
                if info.get(key):
                    return str(info[key])
        elif sys.platform.startswith("linux"):
            real = str(path.resolve())
            best = None
            with open("/proc/mounts", encoding="utf-8") as mounts:
                for line in mounts:
                    fields = line.split()
                    if len(fields) < 3:
                        continue
                    mount = fields[1].replace("\\040", " ")
                    if real == mount or real.startswith(mount.rstrip("/") + "/"):
                        if best is None or len(mount) > len(best[0]):
                            best = (mount, fields[2])
            return best[1] if best else None
    except Exception:
        return None
    return None


def nearest_existing(path):
    p = path
    while not p.exists():
        if p.parent == p:
            return p
        p = p.parent
    return p


def symlink_components(path):
    """Existing components of path that are symlinks, as (link, target) pairs."""
    found = []
    cur = Path(path.anchor)
    for part in path.parts[1:]:
        cur = cur / part
        if cur.is_symlink():
            try:
                found.append((cur, cur.resolve()))
            except OSError:
                found.append((cur, None))
        elif not os.path.lexists(cur):
            break
    return found


def cleanup():
    for p in probes:
        for candidate in (p, p.with_name("._" + p.name)):
            try:
                candidate.unlink()
            except OSError:
                pass


def probe_dir(directory, label):
    """Probe hardlinks, modes and case sensitivity in directory. Returns the probe file."""
    try:
        fd, name = tempfile.mkstemp(prefix=".ark-probe-", dir=str(directory))
    except OSError as e:
        refusals.append(f"{label}: cannot create a probe file in {directory} ({e}); "
                        "the build could not write there either")
        return None
    probe = Path(name)
    probes.append(probe)
    with os.fdopen(fd, "wb") as f:
        f.write(b"ark filesystem probe\n")

    # Executable bit must survive, or launchers/readers in the pack lose +x.
    try:
        os.chmod(probe, 0o751)
        mode = stat.S_IMODE(probe.stat().st_mode)
    except OSError as e:
        mode = None
        warnings.append(f"{label}: chmod probe failed in {directory} ({e})")
    if mode is not None:
        if mode == 0o751:
            ok_lines.append(f"{label}: executable bit preserved")
        else:
            refusals.append(f"{label}: file modes are not preserved (chmod 751 reads back "
                            f"{oct(mode)}) — launchers and reader binaries would lose +x; "
                            "build on APFS/ext4/NTFS instead")
    # Hardlink within the directory.
    link = probe.with_name(probe.name + ".link")
    probes.append(link)
    try:
        os.link(probe, link)
        same = (probe.stat().st_ino == link.stat().st_ino
                and probe.stat().st_dev == link.stat().st_dev)
        if same:
            ok_lines.append(f"{label}: hardlinks work here")
        else:
            refusals.append(f"{label}: hardlink created a separate file in {directory}")
    except OSError as e:
        refusals.append(f"{label}: hardlinks do not work in {directory} ({e}); "
                        "build_pack.py would silently copy every file instead (~32 GB)")

    # Case sensitivity (warning only: a default APFS volume is insensitive too).
    case_variant = probe.with_name(probe.name.upper())
    probes.append(case_variant)
    if case_variant.exists():
        warnings.append(f"{label}: filesystem is case-insensitive — two pack paths differing "
                        "only by case would collide silently during the build; the pack's "
                        "paths must have no case-only collisions")

    # A macOS external volume is mounted under /Volumes/<name>.
    real = str(directory.resolve())
    if Path(real).parts[:2] == (Path(real).anchor, "Volumes") and sys.platform == "darwin":
        refusals.append(f"{label}: {real} is on an external volume mounted under /Volumes — "
                        "external disks are normally exFAT, which cannot hold hardlinks or modes")
    fstype = filesystem_type(directory)
    if fstype and looks_like_fat(fstype):
        refusals.append(f"{label}: filesystem reports {fstype!r} — exFAT/FAT has no hardlinks, "
                        "no POSIX modes and no symlinks; keep it for archiving a finished pack")
    return probe


def main(argv=None):
    ap = argparse.ArgumentParser(
        description="Check that DOWNLOADS_DIR and OUT_DIR are on a filesystem build_pack.py can build on safely.")
    ap.add_argument("downloads", help="Downloads directory the pack is built from")
    ap.add_argument("out", help="Output pack directory (must not exist yet, not a symlink)")
    ap.add_argument("--allow-copy-fallback", action="store_true",
                    help="Downgrade refusals to warnings (small non-release test builds only)")
    args = ap.parse_args(argv)

    downloads = Path(args.downloads).expanduser()
    out = Path(args.out).expanduser()
    if not downloads.is_absolute():
        downloads = Path.cwd() / downloads
    if not out.is_absolute():
        out = Path.cwd() / out

    try:
        if os.path.islink(out):
            refusals.append(f"output {out} is a symlink (to {out.resolve()}) — build_pack.py "
                            "would fail or write through it to wherever it points; choose a real path")
        elif out.exists():
            refusals.append(f"output {out} already exists — build_pack.py refuses existing "
                            "output directories; choose a brand-new versioned folder")
        for label, given in (("downloads", downloads), ("output", out)):
            for link, target in symlink_components(given):
                # macOS system links (/tmp, /var, /etc -> /private/...) are not user redirection.
                if (sys.platform == "darwin" and target is not None
                        and str(link) in ("/tmp", "/var", "/etc")
                        and str(target) == "/private" + str(link)):
                    continue
                warnings.append(f"{label} path component {link} is a symlink"
                                + (f" to {target}" if target else "")
                                + " — the build would really write to the resolved location; "
                                "confirm it is an internal disk, never an external volume")

        dl_dir = nearest_existing(downloads)
        out_dir = nearest_existing(out.parent)
        dl_real, out_real = dl_dir.resolve(), out_dir.resolve()
        print(f"downloads: {args.downloads} -> {dl_real}"
              + ("" if dl_dir == downloads else f" (probing nearest existing parent {dl_dir})"))
        print(f"output:    {args.out} -> {out_real}/"
              + ("" if out_dir == out.parent else f" (probing nearest existing parent {out_dir})"))

        dl_probe = probe_dir(dl_dir, "downloads")
        out_probe = probe_dir(out_dir, "output folder")

        if dl_dir.exists() and out_dir.exists():
            if dl_real.stat().st_dev != out_real.stat().st_dev:
                refusals.append("downloads and output folder are on different devices — "
                                "hardlinks cannot cross devices, so build_pack.py would copy "
                                "every file (~32 GB); put both on the same filesystem")
            elif dl_probe is not None and out_probe is not None:
                cross = out_probe.with_name(out_probe.name + ".from-downloads")
                probes.append(cross)
                try:
                    os.link(dl_probe, cross)
                    ok_lines.append("downloads -> output: hardlink across both folders works")
                except OSError as e:
                    refusals.append(f"downloads -> output: cannot hardlink into the output "
                                    f"folder ({e}); build_pack.py would copy every file (~32 GB)")
    finally:
        cleanup()

    for line in ok_lines:
        print(f"ok: {line}")
    for line in warnings:
        print(f"WARNING: {line}", file=sys.stderr)
    if refusals and args.allow_copy_fallback:
        for line in refusals:
            print(f"WARNING (downgraded by --allow-copy-fallback): {line}", file=sys.stderr)
        print("RESULT: unsafe for a release build (see warnings); continuing only because "
              "--allow-copy-fallback was passed")
        return 0
    for line in refusals:
        print(f"REFUSED: {line}", file=sys.stderr)
    if refusals:
        print("RESULT: REFUSED — move downloads and the output folder to an internal "
              "hardlink-capable filesystem (same filesystem for both), then re-run this check")
        return 1
    print("RESULT: ok — hardlinks, modes and locations are safe for a build_pack.py build")
    return 0


if __name__ == "__main__":
    sys.exit(main())
