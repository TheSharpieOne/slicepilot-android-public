#!/usr/bin/env python3
"""Validate and upload localized Google Play Store listings (en-US, de-DE, fr-FR, es-ES, it-IT, ru-RU).

Dry-run by default: validates character limits, forbidden strings, and prints a summary.
Pass --apply to create a Play edit, update all listings (and optionally localized phone screenshots),
and commit the edit in one sitting (Play edits expire after ~1 hour).

Usage:
    python3 scripts/upload_play_listings.py
    python3 scripts/upload_play_listings.py --apply
    python3 scripts/upload_play_listings.py --apply --with-screenshots
"""
import argparse
import glob
import json
import os
import sys

PKG = "world.yemyat.slicepilot"
DEFAULT_DIR = "store_listing/play_store"
DEFAULT_SHOTS_DIR = "store_listing/screenshots/localized/android-phone"
DEFAULT_CREDS = "secrets/play-service-account.json"

LIMITS = {
    "title": 30,
    "shortDescription": 80,
    "fullDescription": 4000,
}


def load_and_validate(listings_dir: str) -> dict[str, dict]:
    paths = sorted(glob.glob(os.path.join(listings_dir, "*.json")))
    if not paths:
        sys.exit(f"No listing JSON files found in {listings_dir}")
    listings = {}
    for p in paths:
        locale = os.path.splitext(os.path.basename(p))[0]
        with open(p, encoding="utf-8") as fh:
            data = json.load(fh)
        for field, max_len in LIMITS.items():
            val = data.get(field, "")
            if not val:
                sys.exit(f"{locale}: missing {field}")
            if len(val) > max_len:
                sys.exit(f"{locale}: {field} is {len(val)} chars (limit {max_len})")
            if "YE3D" in val:
                sys.exit(f"{locale}: forbidden 'YE3D' found in {field}")
        listings[locale] = {k: data[k] for k in LIMITS}
    return listings


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dir", default=DEFAULT_DIR)
    ap.add_argument("--shots-dir", default=DEFAULT_SHOTS_DIR)
    ap.add_argument("--creds", default=DEFAULT_CREDS)
    ap.add_argument("--with-screenshots", action="store_true")
    ap.add_argument("--apply", action="store_true")
    a = ap.parse_args()

    listings = load_and_validate(a.dir)
    print(f"Validated {len(listings)} Play Store listings:")
    for loc, d in listings.items():
        shots = sorted(glob.glob(os.path.join(a.shots_dir, loc, "*.png")))
        print(
            f"  {loc}: title={len(d['title'])}/30, "
            f"short={len(d['shortDescription'])}/80, "
            f"full={len(d['fullDescription'])}/4000, "
            f"phone_shots={len(shots)}"
        )

    if not a.apply:
        print("Dry run OK. Pass --apply to commit changes to Google Play.")
        return

    from google.oauth2 import service_account
    from googleapiclient.discovery import build
    from googleapiclient.http import MediaFileUpload

    creds = service_account.Credentials.from_service_account_file(
        a.creds, scopes=["https://www.googleapis.com/auth/androidpublisher"]
    )
    svc = build("androidpublisher", "v3", credentials=creds)
    edit = svc.edits().insert(packageName=PKG, body={}).execute()
    eid = edit["id"]
    print(f"Opened Play edit {eid}")
    try:
        for loc, body in listings.items():
            svc.edits().listings().update(
                packageName=PKG, editId=eid, language=loc, body=body
            ).execute()
            print(f"  Updated listing {loc}")
            if a.with_screenshots:
                shots = sorted(glob.glob(os.path.join(a.shots_dir, loc, "*.png")))
                if shots:
                    svc.edits().images().deleteall(
                        packageName=PKG, editId=eid, language=loc, imageType="phoneScreenshots"
                    ).execute()
                    for sp in shots[:8]:
                        svc.edits().images().upload(
                            packageName=PKG,
                            editId=eid,
                            language=loc,
                            imageType="phoneScreenshots",
                            media_body=MediaFileUpload(sp, mimetype="image/png"),
                        ).execute()
                    print(f"  Uploaded {len(shots[:8])} phoneScreenshots for {loc}")
        svc.edits().commit(packageName=PKG, editId=eid).execute()
        print(f"Committed Play edit {eid}")
    except Exception:
        svc.edits().delete(packageName=PKG, editId=eid).execute()
        raise


if __name__ == "__main__":
    main()
