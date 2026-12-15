#!/usr/bin/env python3
"""Upload a signed pack to the Internet Archive so it can act as the torrent's web seed (BEP 19).

  tools/ia-venv/bin/python -I scripts/ia_upload.py PACK_DIR IDENTIFIER
      [--title TEXT] [--description TEXT | --description-file FILE]
      [--creator TEXT] [--language TEXT] [--collection NAME ...] [--subject TAG ...]
      [--jobs=4] [--done-log=FILE ...] [--verify-timeout=SECONDS] [--no-verify] [--probe]
  ... --reserve-only   claim IDENTIFIER before the torrent is made (see below)
  ... --verify-only    check the item is live and complete; uploads nothing
  ... --dry-run        print the plan and metadata; contacts nothing

Install from scripts/requirements-ia.txt:
  uv venv --python 3.13 tools/ia-venv
  uv pip install --python tools/ia-venv/bin/python --require-hashes -r scripts/requirements-ia.txt
Configure S3 keys with tools/ia-venv/bin/ia configure.
Every file goes to IDENTIFIER/<pack folder name>/<path inside the pack>, with names unchanged, because a
web seed of https://archive.org/download/IDENTIFIER/ is fetched as <that>/<torrent name>/<path>.
(`ia upload --keep-directories` got this wrong: it dropped the slash after the folder name.)
Resumable: files already in the item with the same MD5 are skipped. Uploads --jobs files at a time (default 4). Derive is off (no OCR copies of PDFs).

Ordering matters: the web-seed URL is baked into the torrent, so reserve the identifier and verify the
upload *before* creating or publishing the torrent. A torrent that points at an item that was rejected,
or that later went dark, serves nothing. The release flow is therefore:

  1. --reserve-only with --title/--description: validates the identifier and claims it by uploading the
     pack's smallest file with the item metadata (the first upload creates the item). Refuses if the
     identifier is already in use for other files, is dark, or cannot be confirmed afterwards.
  2. Full upload (the default mode). Resumable; files already present (e.g. the reserve file) are skipped.
  3. The upload then verifies the item itself (polling, because the Archive lists new files only after
     its processing queue catches up) until every pack file is listed with matching size and MD5 and the
     item is not dark, or --verify-timeout expires. --verify-only repeats that check without uploading;
     --metadata-json=FILE checks a saved https://archive.org/metadata/IDENTIFIER response offline.
     Do not publish the torrent until verification passes (--no-verify skips it only as a loud last resort).

Metadata is never hardcoded: --title and --description/--description-file are required for reserve,
upload and --dry-run, checked before anything is sent. --probe additionally fetches the first byte of
every file from the web-seed URL (HTTP 200/206 with the expected total size).
"""
import argparse, hashlib, json, os, re, sys, threading, time
from concurrent.futures import ThreadPoolExecutor, as_completed

IDENT_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{2,99}$")
DEFAULT_SUBJECTS = ["offline", "india", "kiwix", "wikipedia", "health", "maps", "education", "estudely ark"]


def identifier_error(ident):
    """IA identifiers: 3-100 chars of [A-Za-z0-9._-], not starting with '.', '_' or '-' (mirrors the library's S3 rule)."""
    if not ident or len(ident) < 3 or len(ident) > 100:
        return "identifier must be 3-100 characters"
    if not IDENT_RE.match(ident):
        return "identifier may only contain letters, digits, '.', '_' and '-', and must not start with '.', '_' or '-'"
    return None


def md5_file(path):
    h = hashlib.md5()
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(1 << 22), b""):
            h.update(b)
    return h.hexdigest()


def collect_files(pack):
    """Map remote name (<pack folder>/<path inside pack>) -> local path. Hidden files/dirs are skipped, as before."""
    top = os.path.basename(pack)
    files = {}
    for root, dirs, names in os.walk(pack):
        dirs[:] = sorted(d for d in dirs if not d.startswith("."))
        for n in sorted(names):
            if n.startswith("."):
                continue
            p = os.path.join(root, n)
            files[top + "/" + os.path.relpath(p, pack).replace(os.sep, "/")] = p
    return top, files


def _remote_size(value):
    try:
        return int(str(value))
    except (TypeError, ValueError):
        return None


def remote_from_item(item):
    metadata = getattr(item, "metadata", None) or {}
    is_dark = getattr(item, "is_dark", None)
    if is_dark is None:
        is_dark = metadata.get("is_dark")
    return {
        "exists": bool(getattr(item, "exists", False)),
        "is_dark": bool(is_dark) if is_dark is not None else None,
        "files": list(getattr(item, "files", None) or []),
        "metadata": metadata,
    }


def remote_from_json(data):
    """Normalise a saved https://archive.org/metadata/IDENTIFIER response (offline --verify-only)."""
    if not isinstance(data, dict):
        data = {}
    metadata = data.get("metadata") if isinstance(data.get("metadata"), dict) else {}
    is_dark = data.get("is_dark")
    if is_dark is None:
        is_dark = metadata.get("is_dark")
    files = data.get("files") if isinstance(data.get("files"), list) else []
    exists = bool(metadata or files or data.get("dir"))
    return {"exists": exists, "is_dark": bool(is_dark) if is_dark is not None else None,
            "files": files, "metadata": metadata}


def get_remote_state(ident):
    from internetarchive import get_item
    return remote_from_item(get_item(ident))


def modify_item_metadata(ident, metadata):
    from internetarchive import get_item
    r = get_item(ident).modify_metadata(metadata)
    code = getattr(r, "status_code", None)
    if code is not None and code != 200:
        raise RuntimeError(f"metadata update for {ident} returned HTTP {code}")
    return r


def put_file(ident, key, path, meta):
    from internetarchive import get_item
    it = get_item(ident)  # one session per thread
    for attempt in range(1, 6):
        try:
            r = it.upload({key: path}, metadata=meta, queue_derive=False,
                          retries=20, retries_sleep=30, verbose=False, validate_identifier=True)
            if r and all(x.status_code == 200 for x in r):
                return
            print(f"  retry {attempt} {key}: {[x.status_code for x in r]}", flush=True)
        except Exception as e:
            print(f"  retry {attempt} {key}: {e}", flush=True)
        time.sleep(60)
    raise RuntimeError(f"FAILED {key}")


def check_remote(ident, top, expected, remote, expect_title=None, *, compare_md5=True):
    """Errors if the item is missing/dark or its files do not exactly match the pack.

    expected: remote name -> (size, md5 hexdigest). Files outside <top>/ (Archive system files
    such as the item's own metadata XML) are ignored; everything under <top>/ must match exactly.
    """
    errors = []
    if not remote.get("exists"):
        errors.append(f"item {ident} does not exist on the Archive")
    if remote.get("is_dark"):
        errors.append(f"item {ident} is dark (not publicly downloadable)")
    remote_map = {}
    for f in remote.get("files") or []:
        if isinstance(f, dict) and f.get("name"):
            remote_map[f["name"]] = (_remote_size(f.get("size")), (f.get("md5") or "").lower() or None)
    prefix = top + "/"
    for name in sorted(expected):
        size, md5v = expected[name]
        if name not in remote_map:
            errors.append(f"missing on Archive: {name}")
            continue
        rsize, rmd5 = remote_map[name]
        if rsize != size:
            errors.append(f"size mismatch {name}: pack {size}, Archive {rsize}")
        elif not rmd5:
            errors.append(f"MD5 not listed yet for {name}")
        elif compare_md5 and rmd5 != md5v:
            errors.append(f"MD5 mismatch {name}: pack {md5v}, Archive {rmd5}")
    for name in sorted(remote_map):
        if name.startswith(prefix) and name not in expected:
            errors.append(f"extra file on Archive (not in pack): {name}")
    if expect_title is not None:
        title = (remote.get("metadata") or {}).get("title")
        if isinstance(title, list):
            title = title[0] if title else None
        if title != expect_title:
            errors.append(f"title mismatch: expected {expect_title!r}, Archive has {title!r}")
    return errors


def probe_web_seed(ident, expected):
    """First-byte Range fetch of every file via the web-seed URL; errors if any file is unreachable or the wrong size."""
    import urllib.error, urllib.parse, urllib.request
    errors = []
    for name in sorted(expected):
        size, _md5v = expected[name]
        url = "https://archive.org/download/" + ident + "/" + urllib.parse.quote(name, safe="/")
        req = urllib.request.Request(url, headers={"Range": "bytes=0-0"})
        try:
            with urllib.request.urlopen(req, timeout=60) as resp:
                status = resp.getcode()
                total = None
                crange = resp.headers.get("Content-Range", "")
                if "/" in crange:
                    try:
                        total = int(crange.rsplit("/", 1)[1])
                    except ValueError:
                        total = None
                if status not in (200, 206):
                    errors.append(f"web seed {url}: HTTP {status}")
                elif total is not None and total != size:
                    errors.append(f"web seed {url}: total size {total}, pack {size}")
                elif size == 0 and status == 200 and resp.read(1):
                    errors.append(f"web seed {url}: nonempty body for empty pack file")
        except Exception as e:
            errors.append(f"web seed {url}: {e}")
        if len(errors) >= 20:
            errors.append("... (probe stopped after 20 errors)")
            break
    return errors


def wait_for_check(ident, top, expected, timeout, expect_title=None, fetch=None, interval=60):
    """Poll the item until check_remote passes or timeout (seconds) expires. Returns (state, errors)."""
    if fetch is None:
        fetch = get_remote_state
    deadline = time.time() + max(timeout, 0)
    while True:
        try:
            state = fetch(ident)
        except Exception as e:
            state, errors = None, [f"could not fetch item {ident}: {e}"]
        else:
            errors = check_remote(ident, top, expected, state, expect_title)
        if not errors:
            return state, []
        if time.time() >= deadline:
            return state, errors
        print(f"  not complete yet ({len(errors)} problem(s)); rechecking in {interval}s", flush=True)
        time.sleep(min(interval, max(deadline - time.time(), 1)))


def refused(msg):
    print(f"REFUSED: {msg}", file=sys.stderr, flush=True)
    return 1


def show_errors(errors, limit=20):
    shown = errors[:limit]
    for e in shown:
        print(f"  {e}", flush=True)
    if len(errors) > len(shown):
        print(f"  ... and {len(errors) - len(shown)} more problem(s)", flush=True)


def build_metadata(a, description):
    return {
        "mediatype": "data",
        "collection": a.collection if a.collection else ["opensource_media"],
        "title": a.title,
        "description": description,
        "subject": a.subject if a.subject else list(DEFAULT_SUBJECTS),
        "language": a.language,
        "creator": a.creator,
    }


def main(argv=None):
    ap = argparse.ArgumentParser(description="Upload a signed pack to the Internet Archive as the torrent's web seed (BEP 19). See the module docstring for the reserve/upload/verify ordering.")
    ap.add_argument("pack", help="pack directory; its folder name becomes the top folder inside the item")
    ap.add_argument("identifier", help="Internet Archive item identifier, e.g. estudely-ark-v1.1-2027-01")
    ap.add_argument("--title", help="item title (required for reserve/upload/dry-run; never hardcoded)")
    ap.add_argument("--description", help="item description text (required like --title unless --description-file is given)")
    ap.add_argument("--description-file", help="file holding the item description (mutually exclusive with --description)")
    ap.add_argument("--creator", default="Estudely Ark")
    ap.add_argument("--language", default="eng")
    ap.add_argument("--collection", action="append", default=None, help="collection name (repeatable; default opensource_media)")
    ap.add_argument("--subject", action="append", default=None, help="subject tag (repeatable; replaces the defaults when given)")
    ap.add_argument("--jobs", type=int, default=4, help="files uploaded at a time (default 4)")
    ap.add_argument("--done-log", action="append", default=[], metavar="FILE", help="log of an earlier run whose accepted (HTTP 200) files count as done (repeatable)")
    ap.add_argument("--dry-run", action="store_true", help="print the plan and metadata; contact nothing")
    ap.add_argument("--reserve-only", action="store_true", help="validate and claim IDENTIFIER (smallest-file upload) without uploading the rest")
    ap.add_argument("--verify-only", action="store_true", help="check the item is live and complete against the pack; upload nothing")
    ap.add_argument("--metadata-json", metavar="FILE", help="verify-only: check this saved archive.org/metadata response instead of fetching it")
    ap.add_argument("--verify-timeout", type=int, default=3600, metavar="SECONDS", help="how long the upload polls for a complete, live item (default 3600)")
    ap.add_argument("--reserve-timeout", type=int, default=300, metavar="SECONDS", help="how long --reserve-only polls to confirm the claim (default 300)")
    ap.add_argument("--no-verify", action="store_true", help="upload mode only: skip post-upload verification (loud warning; do not publish the torrent unverified)")
    ap.add_argument("--probe", action="store_true", help="also Range-fetch the first byte of every file from the web-seed URL when verifying")
    a = ap.parse_args(argv)

    modes = [name for name, on in (("--dry-run", a.dry_run), ("--reserve-only", a.reserve_only), ("--verify-only", a.verify_only)) if on]
    if len(modes) > 1:
        ap.error(f"choose at most one of {' '.join(modes)}")
    if a.metadata_json and not a.verify_only:
        ap.error("--metadata-json only makes sense with --verify-only")
    if a.no_verify and (a.verify_only or a.reserve_only or a.dry_run):
        ap.error("--no-verify only makes sense with a full upload")
    if a.jobs < 1:
        ap.error("--jobs must be at least 1")

    pack = os.path.abspath(a.pack.rstrip("/"))
    ident = a.identifier
    if not os.path.isdir(pack):
        return refused(f"not a directory: {pack}")
    err = identifier_error(ident)
    if err:
        return refused(f"invalid identifier {ident!r}: {err}")

    top, files = collect_files(pack)
    if not files:
        return refused(f"no files found in pack {pack}")
    sizes = {k: os.path.getsize(p) for k, p in files.items()}
    total = sum(sizes.values())
    web_seed = f"https://archive.org/download/{ident}/"
    print(f"{len(files)} files, {total / 1e9:.2f} GB -> https://archive.org/details/{ident}/{top}/", flush=True)
    print(f"web seed to bake into the torrent: {web_seed}", flush=True)

    description = None
    metadata = None
    if not a.verify_only:
        if a.description and a.description_file:
            ap.error("--description and --description-file are mutually exclusive")
        if a.description_file:
            try:
                with open(a.description_file, encoding="utf-8") as f:
                    description = f.read().rstrip("\n")
            except OSError as e:
                return refused(f"cannot read --description-file {a.description_file}: {e}")
        elif a.description:
            description = a.description
        missing = []
        if not (a.title and a.title.strip()):
            missing.append("--title")
        if not (description and description.strip()):
            missing.append("--description or --description-file")
        if missing:
            return refused("item metadata is required (nothing is hardcoded): pass " + " and ".join(missing))
        metadata = build_metadata(a, description)

    # A resumed upload can reuse a comparison for the post-upload check in
    # this process, but never after a local replacement or modification.
    digests = {}

    def local_md5(key):
        info = os.stat(files[key])
        stamp = (info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns, info.st_ctime_ns)
        if key not in digests or digests[key][0] != stamp:
            digests[key] = (stamp, md5_file(files[key]))
        return digests[key][1]

    def expected_all():
        return {key: (sizes[key], local_md5(key)) for key in files}

    if a.dry_run:
        print(f"title: {metadata['title']}")
        print(f"creator: {metadata['creator']}; language: {metadata['language']}; collection: {', '.join(metadata['collection'])}")
        print(f"subjects: {', '.join(metadata['subject'])}")
        print(f"description: {metadata['description'][:120]}{'...' if len(metadata['description']) > 120 else ''}")
        for k in list(files)[:5]:
            print(" ", k)
        if len(files) > 5:
            print(f"  ... and {len(files) - 5} more")
        print("dry run: nothing uploaded, identifier not reserved")
        return 0

    if a.verify_only:
        if a.metadata_json:
            try:
                with open(a.metadata_json, encoding="utf-8") as f:
                    remote = remote_from_json(json.load(f))
            except (OSError, ValueError) as e:
                return refused(f"cannot read --metadata-json {a.metadata_json}: {e}")
        else:
            try:
                remote = get_remote_state(ident)
            except Exception as e:
                return refused(f"could not fetch item {ident}: {e}")
        # Check names, availability and sizes before reading large local files.
        expected = {key: (size, None) for key, size in sizes.items()}
        errors = check_remote(ident, top, expected, remote, a.title, compare_md5=False)
        if not errors:
            expected = expected_all()
            errors = check_remote(ident, top, expected, remote, a.title)
        if errors:
            print(f"REFUSED: item {ident} is not live and complete for pack {top}:", file=sys.stderr, flush=True)
            show_errors(errors)
            print("do not publish a torrent pointing at this web seed yet", file=sys.stderr, flush=True)
            return 1
        if a.probe:
            perrors = probe_web_seed(ident, expected)
            if perrors:
                print(f"REFUSED: web seed {web_seed} did not serve every pack file:", file=sys.stderr, flush=True)
                show_errors(perrors)
                return 1
        print(f"OK: item {ident} is live and complete: {len(expected)} file(s) under {top}/ match the pack "
              f"(names, sizes, MD5s)" + (" and answer at the web seed" if a.probe else ""))
        return 0

    if a.reserve_only:
        try:
            remote = get_remote_state(ident)
        except Exception as e:
            return refused(f"could not fetch item {ident}: {e}")
        if remote.get("is_dark"):
            return refused(f"item {ident} is dark; pick a different identifier (the web seed would serve nothing)")
        prefix = top + "/"
        present = {f["name"]: f for f in (remote.get("files") or []) if isinstance(f, dict) and f.get("name", "").startswith(prefix)}
        if remote.get("exists") and present:
            # Already claimed (maybe by an earlier reserve/upload): every listed pack file must match.
            errors = []
            for name in sorted(present):
                if name not in files:
                    errors.append(f"extra file on Archive (not in pack): {name}")
                    continue
                rsize, rmd5 = _remote_size(present[name].get("size")), (present[name].get("md5") or "").lower() or None
                if rsize != sizes[name]:
                    errors.append(f"size mismatch {name}: pack {sizes[name]}, Archive {rsize}")
                elif rmd5 and rmd5 != md5_file(files[name]):
                    errors.append(f"MD5 mismatch {name}")
            title = (remote.get("metadata") or {}).get("title")
            if isinstance(title, list):
                title = title[0] if title else None
            if title is not None and title != metadata["title"]:
                errors.append(f"title mismatch: expected {metadata['title']!r}, Archive has {title!r}")
            if errors:
                print(f"REFUSED: identifier {ident} is already in use and does not match this pack:", file=sys.stderr, flush=True)
                show_errors(errors)
                return 1
            print(f"OK: identifier {ident} is already claimed for this pack ({len(present)} file(s) present); "
                  f"run the full upload, then --verify-only")
            return 0
        if remote.get("exists"):
            # Metadata shell with no files yet: set the item metadata, then confirm.
            try:
                modify_item_metadata(ident, metadata)
            except Exception as e:
                return refused(f"item {ident} exists as an empty shell but its metadata could not be set: {e}")
            remote = get_remote_state(ident)
            if not remote.get("exists") or remote.get("is_dark"):
                return refused(f"reservation of {ident} could not be confirmed after setting metadata")
            print(f"OK: identifier {ident} already existed as an empty shell; metadata set and item live")
            print(f"reserve confirmed: bake {web_seed} into the torrent only after upload + --verify-only pass")
            return 0
        # Free identifier: claim it by uploading the smallest pack file with the metadata (first upload creates the item).
        # Prefer a non-empty file: a zero-byte claim is pointless if the Archive declines empty uploads.
        claim_pool = [kv for kv in files.items() if sizes[kv[0]] > 0] or list(files.items())
        small_key, small_path = min(claim_pool, key=lambda kv: (sizes[kv[0]], kv[0]))
        print(f"claiming {ident} with its smallest file: {small_key} ({sizes[small_key]} bytes)", flush=True)
        try:
            put_file(ident, small_key, small_path, metadata)
        except Exception as e:
            return refused(f"could not claim identifier {ident} ({e}); do not bake {web_seed} into a release torrent")
        # For a claim, one listed file on a live item is enough (full completeness is --verify-only's job):
        deadline = time.time() + max(a.reserve_timeout, 0)
        confirmed = False
        while True:
            try:
                now_state = get_remote_state(ident)
            except Exception:
                now_state = None
            if now_state and now_state.get("exists") and not now_state.get("is_dark"):
                names = {f.get("name") for f in (now_state.get("files") or []) if isinstance(f, dict)}
                if small_key in names:
                    confirmed = True
                    break
            if time.time() >= deadline:
                break
            time.sleep(min(15, max(deadline - time.time(), 1)))
        if not confirmed:
            return refused(f"identifier {ident} appeared free and a claim file was accepted, but the item could not be "
                           f"confirmed live on the Archive within {a.reserve_timeout}s; do not bake {web_seed} into a release torrent yet")
        print(f"OK: identifier {ident} reserved (item live, claimed with {small_key})")
        print(f"next: full upload, then --verify-only must pass before the torrent is published with web seed {web_seed}")
        return 0

    # Full upload.
    try:
        remote = get_remote_state(ident)
    except Exception as e:
        return refused(f"could not fetch item {ident}: {e}")
    if remote.get("is_dark"):
        return refused(f"item {ident} is dark; fix or re-upload the item before publishing any torrent that uses {web_seed}")
    have = {f["name"]: f for f in (remote.get("files") or []) if isinstance(f, dict) and f.get("name")}
    done = sent = 0
    t0 = time.time()
    first = not remote.get("exists")
    todo = []
    # Files an earlier run logged as accepted (HTTP 200) count as done even before the Archive lists them:
    # it adds uploads to the item's file list only after its own processing queue catches up.
    accepted = set()
    for log in a.done_log:
        try:
            fh = open(log, encoding="utf-8")
        except OSError as e:
            return refused(f"cannot read --done-log {log}: {e}")
        with fh:
            for line in fh:
                k = line.rstrip("\n").rsplit("  ", 1)[-1]
                if k.startswith(top + "/") and "GB" in line:
                    accepted.add(k)
    for key, path in files.items():
        size = sizes[key]
        listed = have.get(key)
        if ((listed is None and key in accepted) or
                (listed and _remote_size(listed.get("size")) == size and listed.get("md5")
                 and listed["md5"].lower() == local_md5(key))):
            done += size
        else:
            todo.append((key, path, size))
    print(f"already on the Archive: {done / 1e9:.2f} GB; to upload: {len(todo)} files, {sum(s for _, _, s in todo) / 1e9:.2f} GB, {a.jobs} at a time", flush=True)

    if first and todo:  # the first upload creates the item and sets its metadata
        k, p, s = todo.pop(0)
        try:
            put_file(ident, k, p, metadata)
        except Exception as e:
            return refused(str(e))
        done += s; sent += s
        print(f"{done / 1e9:7.2f}/{total / 1e9:.2f} GB  {k}", flush=True)

    lock = threading.Lock()
    failed = []
    with ThreadPoolExecutor(max_workers=a.jobs) as pool:
        futs = {pool.submit(put_file, ident, k, p, None): (k, s) for k, p, s in todo}
        for f in as_completed(futs):
            k, s = futs[f]
            try:
                f.result()
            except Exception as e:
                failed.append(k); print(e, flush=True); continue
            with lock:
                done += s; sent += s
                rate = sent / max(time.time() - t0, 1)
                print(f"{done / 1e9:7.2f}/{total / 1e9:.2f} GB  {rate / 1e6:5.2f} MB/s  {k}", flush=True)
    if failed:
        print(f"REFUSED: {len(failed)} files failed; run again to retry them (torrent must not be published yet)", file=sys.stderr, flush=True)
        return 1
    print("upload complete", flush=True)

    if a.no_verify:
        print(f"WARNING: post-upload verification skipped (--no-verify); item {ident} is NOT verified live and complete. "
              f"Run --verify-only and do not publish the torrent until it passes.", flush=True)
        return 0
    print(f"verifying item {ident} is live and complete (polling up to {a.verify_timeout}s)...", flush=True)
    expected = expected_all()
    state, errors = wait_for_check(ident, top, expected, a.verify_timeout, metadata["title"])
    if errors:
        print(f"REFUSED: uploaded files were accepted, but item {ident} is not (yet) live and complete:", file=sys.stderr, flush=True)
        show_errors(errors)
        print(f"do not publish a torrent pointing at {web_seed} yet; re-run with --verify-only until it passes", file=sys.stderr, flush=True)
        return 1
    if a.probe:
        perrors = probe_web_seed(ident, expected)
        if perrors:
            print(f"REFUSED: web seed {web_seed} did not serve every pack file:", file=sys.stderr, flush=True)
            show_errors(perrors)
            return 1
    print(f"OK: item {ident} is live and complete: {len(expected)} file(s) under {top}/ match the pack "
          f"(names, sizes, MD5s)" + (" and answer at the web seed" if a.probe else ""))
    print(f"torrent may now be created/published with web seed {web_seed}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
