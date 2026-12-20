#!/usr/bin/env python3
"""Replace the App Store screenshots of the editable iOS version, in the order given.

Uses the same ASC_KEY_ID / ASC_ISSUER_ID / ASC_KEY_PATH key as asc_metadata.py. Each --set
replaces every screenshot of that display type with the listed files, in that order:

    asc_screenshots.py --set APP_IPHONE_67=a.png,b.png --set APP_IPAD_PRO_3GEN_129=c.png [--apply]

APP_IPHONE_67 is the 6.9"/6.7" slot (1320x2868 accepted); APP_IPAD_PRO_3GEN_129 is the 13" iPad
slot (2064x2752 accepted); APP_IPHONE_DUO is the foldable iPhone Duo (outer screen 1398x2034,
inner 2853x2007, either orientation). Without --apply it only checks the files and prints the plan.
"""
import argparse
import hashlib
import os
import struct
import sys
import time
import urllib.request

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from asc_metadata import BUNDLE_ID, LOCALE, Asc  # noqa: E402

SIZES = {
    "APP_IPHONE_67": {(1320, 2868), (1290, 2796), (1260, 2736)},
    "APP_IPAD_PRO_3GEN_129": {(2064, 2752), (2048, 2732)},
    "APP_IPHONE_DUO": {(1398, 2034), (2034, 1398), (2007, 2853), (2853, 2007)},
}


def png_size(path):
    with open(path, "rb") as fh:
        head = fh.read(26)
    if head[:8] != b"\x89PNG\r\n\x1a\n":
        sys.exit(f"{path}: not a PNG")
    w, h = struct.unpack(">II", head[16:24])
    if head[25] in (4, 6):
        sys.exit(f"{path}: has an alpha channel; App Store screenshots must be opaque")
    return w, h


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--set", action="append", required=True, help="DISPLAY_TYPE=file1,file2,...")
    ap.add_argument("--locale", default=LOCALE, help="App Store Connect locale (e.g. en-US, de-DE, fr-FR, es-ES, it, ru)")
    ap.add_argument("--apply", action="store_true")
    a = ap.parse_args()

    plan = {}
    for spec in a.set:
        dtype, _, files = spec.partition("=")
        if dtype not in SIZES:
            sys.exit(f"unknown display type {dtype}")
        paths = [p for p in files.split(",") if p]
        if not 1 <= len(paths) <= 10:
            sys.exit(f"{dtype}: need 1-10 screenshots, got {len(paths)}")
        for p in paths:
            if png_size(p) not in SIZES[dtype]:
                sys.exit(f"{p}: {png_size(p)} is not a valid {dtype} size")
        plan[dtype] = paths
        print(f"{dtype}: " + ", ".join(os.path.basename(p) for p in paths))
    if not a.apply:
        print("dry run: files OK, nothing uploaded")
        return

    asc = Asc(True)
    aid = asc.call("GET", f"/v1/apps?filter[bundleId]={BUNDLE_ID}")["data"][0]["id"]
    ver = [v for v in asc.call("GET", f"/v1/apps/{aid}/appStoreVersions?filter[platform]=IOS")["data"]
           if v["attributes"]["appStoreState"] == "PREPARE_FOR_SUBMISSION"][0]
    vlocs = [x for x in asc.call("GET", f"/v1/appStoreVersions/{ver['id']}/appStoreVersionLocalizations")["data"]
             if x["attributes"]["locale"] == a.locale]
    if not vlocs:
        sys.exit(f"localization {a.locale} not found on editable version; run asc_metadata.py --locale {a.locale} first")
    loc = vlocs[0]
    sets = {s["attributes"]["screenshotDisplayType"]: s["id"]
            for s in asc.call("GET", f"/v1/appStoreVersionLocalizations/{loc['id']}/appScreenshotSets")["data"]}

    for dtype, paths in plan.items():
        sid = sets.get(dtype)
        if sid:
            for old in asc.call("GET", f"/v1/appScreenshotSets/{sid}/appScreenshots")["data"]:
                asc.call("DELETE", f"/v1/appScreenshots/{old['id']}")
        else:
            sid = asc.call("POST", "/v1/appScreenshotSets", {"data": {"type": "appScreenshotSets",
                "attributes": {"screenshotDisplayType": dtype},
                "relationships": {"appStoreVersionLocalization": {"data": {
                    "type": "appStoreVersionLocalizations", "id": loc["id"]}}}}})["data"]["id"]

        ids = []
        for p in paths:
            data = open(p, "rb").read()
            shot = asc.call("POST", "/v1/appScreenshots", {"data": {"type": "appScreenshots",
                "attributes": {"fileName": os.path.basename(p), "fileSize": len(data)},
                "relationships": {"appScreenshotSet": {"data": {"type": "appScreenshotSets", "id": sid}}}}})["data"]
            for op in shot["attributes"]["uploadOperations"]:
                chunk = data[op["offset"]:op["offset"] + op["length"]]
                req = urllib.request.Request(op["url"], data=chunk, method=op["method"],
                                             headers={h["name"]: h["value"] for h in op["requestHeaders"]})
                urllib.request.urlopen(req).read()
            asc.call("PATCH", f"/v1/appScreenshots/{shot['id']}", {"data": {"type": "appScreenshots",
                "id": shot["id"], "attributes": {"uploaded": True,
                                                  "sourceFileChecksum": hashlib.md5(data).hexdigest()}}})
            ids.append(shot["id"])
            print(f"  uploaded {os.path.basename(p)}")

        asc.call("PATCH", f"/v1/appScreenshotSets/{sid}/relationships/appScreenshots",
                 {"data": [{"type": "appScreenshots", "id": i} for i in ids]})

        for _ in range(30):
            states = [asc.call("GET", f"/v1/appScreenshots/{i}")["data"]["attributes"]["assetDeliveryState"]["state"]
                      for i in ids]
            if all(s == "COMPLETE" for s in states) or "FAILED" in states:
                break
            time.sleep(5)
        print(f"{dtype}: {states}")
        if "FAILED" in states:
            sys.exit(f"{dtype}: Apple rejected a screenshot after upload")


if __name__ == "__main__":
    main()
