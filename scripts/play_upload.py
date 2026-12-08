# /// script
# requires-python = ">=3.12"
# dependencies = [
#   "google-api-python-client==2.151.0",
#   "google-auth==2.36.0",
# ]
# ///
"""Upload a signed .aab to Google Play as a DRAFT release (Aman publishes in Console).

  uv run scripts/play_upload.py --list
  uv run scripts/play_upload.py AAB [--track production] [--notes FILE] [--name 2.1.3]

Uses the Play Developer API with the service account key at
~/.estudely/play-service-account.json (never in the repo). The bundle must
already be signed by Aman (scripts/sign_apk.sh); this script never signs.
Release notes default to fastlane/metadata/android/en-US/changelogs/<versionCode>.txt.
Other releases on the track (live or in progress) are kept; an older draft on
the same track is replaced by the new one.
"""
import argparse
import os
import sys
from pathlib import Path

from google.oauth2 import service_account
from googleapiclient.discovery import build
from googleapiclient.http import MediaFileUpload

PACKAGE = "cc.esdy.ark"
REPO = Path(__file__).resolve().parent.parent
DEFAULT_KEY = Path.home() / ".estudely" / "play-service-account.json"


def service(key):
    creds = service_account.Credentials.from_service_account_file(
        str(key), scopes=["https://www.googleapis.com/auth/androidpublisher"])
    return build("androidpublisher", "v3", credentials=creds, cache_discovery=False)


def show_tracks(ap, edit_id):
    for t in ap.edits().tracks().list(packageName=PACKAGE, editId=edit_id).execute().get("tracks", []):
        rels = t.get("releases", [])
        desc = "; ".join(f"{r.get('name', '?')} {r.get('status')} {r.get('versionCodes', [])}" for r in rels) or "(empty)"
        print(f"  {t['track']}: {desc}")


def main():
    p = argparse.ArgumentParser()
    p.add_argument("aab", nargs="?")
    p.add_argument("--track", default="production", help="default production (Aman, 8 Dec 2026: no more test tracks)")
    p.add_argument("--notes", help="release notes file (en-US); default: changelog for the bundle's versionCode")
    p.add_argument("--name", help="release name, default: versionName from the bundle upload")
    p.add_argument("--key", default=str(DEFAULT_KEY))
    p.add_argument("--list", action="store_true", help="show tracks and exit (read-only)")
    a = p.parse_args()

    ap = service(a.key)
    edits = ap.edits()
    edit_id = edits.insert(packageName=PACKAGE, body={}).execute()["id"]
    try:
        if a.list or not a.aab:
            show_tracks(ap, edit_id)
            return
        aab = Path(a.aab)
        print(f"uploading {aab.name} ({aab.stat().st_size} bytes)...", flush=True)
        media = MediaFileUpload(str(aab), mimetype="application/octet-stream", resumable=True, chunksize=8 << 20)
        bundle = edits.bundles().upload(packageName=PACKAGE, editId=edit_id, media_body=media).execute()
        code = int(bundle["versionCode"])
        print(f"uploaded: versionCode {code}, sha256 {bundle.get('sha256')}")

        notes_path = Path(a.notes) if a.notes else REPO / f"fastlane/metadata/android/en-US/changelogs/{code}.txt"
        notes = notes_path.read_text().strip()
        if len(notes) > 500:
            sys.exit(f"release notes are {len(notes)} characters; Play allows 500")
        name = a.name or os.path.basename(aab).removeprefix("EstudelyArk-").removesuffix(".aab")

        track = edits.tracks().get(packageName=PACKAGE, editId=edit_id, track=a.track).execute()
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
