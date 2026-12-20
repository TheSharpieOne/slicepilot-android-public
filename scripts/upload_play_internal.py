#!/usr/bin/env python3
import argparse
import json
import os
import socket

from google.oauth2 import service_account
from googleapiclient.discovery import build
from googleapiclient.http import MediaFileUpload

PACKAGE = "world.yemyat.slicepilot"
SCOPE = "https://www.googleapis.com/auth/androidpublisher"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--key", default="secrets/play-service-account.json")
    parser.add_argument("--bundle", default="android/app/build/outputs/bundle/release/app-release.aab")
    parser.add_argument("--track", default="internal")
    parser.add_argument(
        "--release-name",
        default=None,
        help="Release label shown in the console; omit to let Play show the version code.",
    )
    parser.add_argument(
        "--version-code",
        type=int,
        default=None,
        help="Expected version code; omit to read it from the uploaded bundle.",
    )
    parser.add_argument(
        "--timeout",
        type=int,
        default=900,
        help="Seconds to wait for each API response. The ~90 MB bundle uploads as one "
        "resumable chunk and Play can answer later than the client default of 60 s.",
    )
    parser.add_argument("--status", default="draft", choices=["draft", "inProgress", "halted", "completed"])
    parser.add_argument("--mapping", default="android/app/build/outputs/mapping/release/mapping.txt")
    parser.add_argument(
        "--native-symbols",
        default="android/app/build/outputs/native-debug-symbols/release/native-debug-symbols.zip",
    )
    parser.add_argument(
        "--notes",
        default=(
            "SlicePilot initial internal build.\n"
            "- Foreground slicing with notifications\n"
            "- Open STL/3MF files from Files app\n"
            "- Cute Spirited Away-inspired UI"
        ),
    )
    args = parser.parse_args()

    # build_http() takes no arguments in google-api-python-client 2.x: it reads the
    # timeout from socket.getdefaulttimeout() (60 s), so the ~90 MB bundle upload used
    # to die with TimeoutError while waiting for Play's answer. Set it before building.
    socket.setdefaulttimeout(args.timeout)
    creds = service_account.Credentials.from_service_account_file(args.key, scopes=[SCOPE])
    service = build("androidpublisher", "v3", credentials=creds, num_retries=3)

    edit = service.edits().insert(packageName=PACKAGE, body={}).execute()
    edit_id = edit["id"]
    print(f"Created edit {edit_id}")

    media = MediaFileUpload(
        args.bundle,
        mimetype="application/octet-stream",
        resumable=True,
    )
    bundle = service.edits().bundles().upload(
        packageName=PACKAGE,
        editId=edit_id,
        media_body=media,
    ).execute()
    sha1 = bundle.get("sha1", "")
    uploaded_vc = bundle.get("versionCode")
    if args.version_code is None:
        if uploaded_vc is None:
            raise SystemExit("Uploaded bundle response did not include versionCode; pass --version-code explicitly.")
        version_code = int(uploaded_vc)
    else:
        version_code = args.version_code
        if uploaded_vc is not None and int(uploaded_vc) != version_code:
            raise SystemExit(
                f"Version code mismatch: --version-code={version_code}, but uploaded bundle has versionCode={uploaded_vc}."
            )
    print(f"Uploaded bundle versionCode={version_code} sha1={sha1}")

    if args.mapping and os.path.isfile(args.mapping):
        service.edits().deobfuscationfiles().upload(
            packageName=PACKAGE,
            editId=edit_id,
            apkVersionCode=version_code,
            deobfuscationFileType="proguard",
            media_body=MediaFileUpload(args.mapping, mimetype="application/octet-stream", resumable=True),
        ).execute()
        print(f"Uploaded proguard mapping {args.mapping}")

    if args.native_symbols and os.path.isfile(args.native_symbols):
        service.edits().deobfuscationfiles().upload(
            packageName=PACKAGE,
            editId=edit_id,
            apkVersionCode=version_code,
            deobfuscationFileType="nativeCode",
            media_body=MediaFileUpload(args.native_symbols, mimetype="application/octet-stream", resumable=True),
        ).execute()
        print(f"Uploaded native symbols {args.native_symbols}")

    notes = args.notes
    if os.path.isfile(args.notes):
        try:
            with open(args.notes, encoding="utf-8") as handle:
                notes = handle.read().strip()
        except OSError as exc:
            raise SystemExit(f"Cannot read notes file {args.notes}: {exc}") from exc
    release = {
        "versionCodes": [version_code],
        "status": args.status,
        "releaseNotes": [{"language": "en-US", "text": notes}],
    }
    if args.release_name:
        release["name"] = args.release_name
    track_body = {"track": args.track, "releases": [release]}
    service.edits().tracks().update(
        packageName=PACKAGE,
        editId=edit_id,
        track=args.track,
        body=track_body,
    ).execute()
    print(f"Updated {args.track} track")

    service.edits().commit(packageName=PACKAGE, editId=edit_id).execute()
    print("Committed edit")


if __name__ == "__main__":
    main()
