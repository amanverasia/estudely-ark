# /// script
# requires-python = ">=3.12"
# dependencies = [
#   "google-api-python-client==2.151.0",
#   "google-auth==2.36.0",
# ]
# ///
"""Upload a signed .aab to Google Play as a DRAFT release (Aman publishes in Console).

  uv run scripts/play_upload.py --list
  uv run scripts/play_upload.py AAB [--dry-run] [--track production] [--notes FILE] [--name 2.1.3]

Uses the Play Developer API with the service account key at
~/.estudely/play-service-account.json (never in the repo). The bundle must
already be signed by Aman (scripts/sign_apk.sh); this script never signs.
Release notes default to fastlane/metadata/android/en-US/changelogs/<versionCode>.txt.
Requires bundletool and a JDK for local validation before opening a Play edit.
Other releases on the track (live or in progress) are kept; an older draft on
the same track is replaced by the new one.
"""
import argparse
import os
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

PACKAGE = "cc.esdy.ark"
REPO = Path(__file__).resolve().parent.parent
DEFAULT_KEY = Path.home() / ".estudely" / "play-service-account.json"


def service(key):
    from google.oauth2 import service_account
    from googleapiclient.discovery import build

    creds = service_account.Credentials.from_service_account_file(
        str(key), scopes=["https://www.googleapis.com/auth/androidpublisher"])
    return build("androidpublisher", "v3", credentials=creds, cache_discovery=False)


def show_tracks(ap, edit_id):
    for t in ap.edits().tracks().list(packageName=PACKAGE, editId=edit_id).execute().get("tracks", []):
        rels = t.get("releases", [])
        desc = "; ".join(f"{r.get('name', '?')} {r.get('status')} {r.get('versionCodes', [])}" for r in rels) or "(empty)"
        print(f"  {t['track']}: {desc}")


def validate_bundle(aab):
    """Check the actual upload, not a version inferred from its filename."""
    java = Path(shutil.which("java") or "java").resolve()
    signer = java.with_name("jarsigner")
    tool = os.environ.get("BUNDLETOOL_JAR")
    command = [str(java), "-jar", tool] if tool else ["bundletool"]
    bundle = f"--bundle={aab.resolve()}"
    try:
        subprocess.run([*command, "validate", bundle], check=True, capture_output=True, text=True)
        result = subprocess.run([*command, "dump", "manifest", bundle, "--module=base"],
                                check=True, capture_output=True, text=True)
        manifest = ET.fromstring(result.stdout)
        if manifest.get("package") != PACKAGE:
            sys.exit(f"expected bundle for {PACKAGE}, got {manifest.get('package')!r}")
        code = int(manifest.get("{http://schemas.android.com/apk/res/android}versionCode", ""))
        if code <= 0:
            raise ValueError
        # jarsigner normally exits 0 even for unsigned files. In strict mode
        # bit 4 is expected for a self-signed Android certificate, bit 16
        # means at least one entry is unsigned.
        result = subprocess.run([str(signer), "-J-Duser.language=en", "-verify", "-strict", str(aab.resolve())],
                                capture_output=True, text=True)
        if result.returncode not in (0, 4) or "jar verified" not in result.stdout.lower():
            sys.exit(f"cannot verify bundle signature: {result.stderr or result.stdout}")
        return code
    except OSError as e:
        sys.exit(f"cannot run bundle validation: {e}. Install a JDK and bundletool, or set BUNDLETOOL_JAR.")
    except subprocess.CalledProcessError as e:
        sys.exit(f"cannot validate {aab}: {e.stderr.strip() or e.stdout.strip() or e}")
    except (ValueError, ET.ParseError):
        sys.exit(f"invalid manifest or versionCode in {aab}")


def read_notes(notes_path):
    try:
        notes = notes_path.read_text(encoding="utf-8").strip()
    except (OSError, UnicodeError) as e:
        sys.exit(f"cannot read changelog {notes_path}: {e}. Nothing was released; pass --notes FILE or add the changelog.")
    if not notes:
        sys.exit(f"empty changelog: {notes_path}")
    if len(notes) > 500:
        sys.exit(f"release notes are {len(notes)} characters; Play allows 500")
    return notes


def changelog(code):
    return REPO / f"fastlane/metadata/android/en-US/changelogs/{code}.txt"


def main(argv=None):
    p = argparse.ArgumentParser(description="Check a signed Android bundle and create a Google Play draft.")
    p.add_argument("aab", nargs="?")
    p.add_argument("--track", default="production", help="default production (Aman, 8 Dec 2026: no more test tracks)")
    p.add_argument("--notes", help="release notes file (en-US); default: changelog for the versionCode read by bundletool")
    p.add_argument("--name", help="release name, default: versionName from the bundle upload")
    p.add_argument("--key", default=str(DEFAULT_KEY))
    p.add_argument("--list", action="store_true", help="show tracks and exit (read-only)")
    p.add_argument("--dry-run", action="store_true", help="check the bundle and notes locally without Play access")
    a = p.parse_args(argv)

    listing = a.list or not a.aab
    if listing and a.dry_run:
        p.error("--dry-run requires a bundle and cannot be used with --list")
    if not listing:
        aab = Path(a.aab)
        if not aab.is_file() or aab.suffix.lower() != ".aab":
            sys.exit(f"expected an existing .aab file: {aab}")
        if not a.track.strip():
            p.error("--track must be a non-empty Play track name")
        local_code = validate_bundle(aab)
        notes = read_notes(Path(a.notes) if a.notes else changelog(local_code))
        if a.dry_run:
            print(f"Dry run: verified {PACKAGE}, versionCode {local_code}, {len(notes)} characters of release notes.")
            return

    from googleapiclient.errors import HttpError
    from googleapiclient.http import MediaFileUpload
    ap = service(a.key)
    edits = ap.edits()
    edit_id = edits.insert(packageName=PACKAGE, body={}).execute()["id"]
    try:
        if listing:
            show_tracks(ap, edit_id)
            return
        try:
            track = edits.tracks().get(packageName=PACKAGE, editId=edit_id, track=a.track).execute()
        except HttpError as e:
            if e.resp.status in (400, 404):
                print("Available tracks:")
                show_tracks(ap, edit_id)
                sys.exit(f"unknown Play track {a.track!r}")
            raise
        print(f"uploading {aab.name} ({aab.stat().st_size} bytes)...", flush=True)
        media = MediaFileUpload(str(aab), mimetype="application/octet-stream", resumable=True, chunksize=8 << 20)
        bundle = edits.bundles().upload(packageName=PACKAGE, editId=edit_id, media_body=media).execute()
        code = int(bundle["versionCode"])
        print(f"uploaded: versionCode {code}, sha256 {bundle.get('sha256')}")
        if code != local_code:
            sys.exit(f"uploaded versionCode {code} differs from the checked bundle ({local_code}); discarding edit")

        name = a.name or os.path.basename(aab).removeprefix("EstudelyArk-").removesuffix(".aab")

        kept = [r for r in track.get("releases", []) if r.get("status") != "draft"]
        draft = {"name": name, "versionCodes": [str(code)], "status": "draft",
                 "releaseNotes": [{"language": "en-US", "text": notes}]}
        edits.tracks().update(packageName=PACKAGE, editId=edit_id, track=a.track,
                              body={"track": a.track, "releases": kept + [draft]}).execute()
        edits.commit(packageName=PACKAGE, editId=edit_id).execute()
        edit_id = None
        print(f"committed: draft release '{name}' ({code}) on track '{a.track}'. "
              "Review and roll it out in Play Console.")
    finally:
        if edit_id:
            edits.delete(packageName=PACKAGE, editId=edit_id).execute()


if __name__ == "__main__":
    main()
