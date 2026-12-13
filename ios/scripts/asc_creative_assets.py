#!/usr/bin/env python3
"""Upload App Store creative assets (product page header, search results art) into the app's asset
library and place them on the version's en-US localization, replacing any previous placement of the
same type. Images come from store_listing/ios_creative/build.sh. Never submits for review.

    asc_creative_assets.py --version 1.0.0 \\
        --asset PRODUCT_PAGE_HEADER_ASSET=store_listing/ios_creative/header-3840x1646.png \\
        --asset APP_STORE_SEARCH_RESULTS_ASSET=store_listing/ios_creative/search-3840x2560.png [--apply]
"""
import argparse
import os
import sys
import time
import urllib.request

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from asc_metadata import BUNDLE_ID, LOCALE, Asc  # noqa: E402

TYPES = {"PRODUCT_PAGE_HEADER_ASSET", "APP_STORE_SEARCH_RESULTS_ASSET"}


def upload_image(asc, library_id, path):
    data = open(path, "rb").read()
    img = asc.call("POST", "/v1/appAssetLibraryImages", {"data": {
        "type": "appAssetLibraryImages",
        "attributes": {"category": "CREATIVE_ASSETS", "fileName": os.path.basename(path), "fileSize": len(data)},
        "relationships": {"assetLibrary": {"data": {"type": "appAssetLibraries", "id": library_id}}}}})["data"]
    for op in img["attributes"]["uploadOperations"]:
        chunk = data[op["offset"]:op["offset"] + op["length"]]
        req = urllib.request.Request(op["url"], method=op["method"], data=chunk,
                                     headers={h["name"]: h["value"] for h in op["requestHeaders"]})
        urllib.request.urlopen(req).read()
    asc.call("PATCH", f"/v1/appAssetLibraryImages/{img['id']}", {"data": {
        "type": "appAssetLibraryImages", "id": img["id"],
        "attributes": {"uploaded": True}}})
    for _ in range(60):
        state = asc.call("GET", f"/v1/appAssetLibraryImages/{img['id']}")["data"]["attributes"]["state"]
        if state not in ("AWAITING_UPLOAD", "UPLOAD_COMPLETE", "PROCESSING"):
            break
        time.sleep(5)
    print(f"  image {img['id']} {os.path.basename(path)}: {state}")
    if "FAIL" in state:
        sys.exit("image processing failed")
    return img["id"]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--version", required=True)
    ap.add_argument("--asset", action="append", required=True, help="PLACEMENT_TYPE=path.png")
    ap.add_argument("--apply", action="store_true")
    args = ap.parse_args()
    assets = [a.split("=", 1) for a in args.asset]
    for kind, path in assets:
        if kind not in TYPES or not os.path.isfile(path):
            sys.exit(f"bad --asset {kind}={path}")

    asc = Asc(args.apply)
    app = asc.call("GET", f"/v1/apps?filter[bundleId]={BUNDLE_ID}")["data"][0]["id"]
    ver = asc.call("GET", f"/v1/apps/{app}/appStoreVersions?filter[versionString]={args.version}"
                          "&filter[platform]=IOS")["data"][0]["id"]
    loc = next(x["id"] for x in asc.call("GET", f"/v1/appStoreVersions/{ver}/appStoreVersionLocalizations")["data"]
               if x["attributes"]["locale"] == LOCALE)
    library = asc.call("GET", f"/v1/apps/{app}/assetLibrary")["data"]["id"]
    existing = asc.call("GET", f"/v1/appStoreVersionLocalizations/{loc}/placements?limit=200")["data"]

    for kind, path in assets:
        print(f"{kind} <- {path}")
        old = [p["id"] for p in existing if p["attributes"]["placementType"] == kind]
        if not args.apply:
            print(f"  [dry-run] upload, replace {len(old)} existing placement(s)")
            continue
        image = upload_image(asc, library, path)
        for pid in old:
            asc.call("DELETE", f"/v1/appAssetLibraryPlacements/{pid}")
        placed = asc.call("POST", "/v1/appAssetLibraryPlacements", {"data": {
            "type": "appAssetLibraryPlacements", "attributes": {"placementType": kind},
            "relationships": {
                "appStoreVersionLocalization": {"data": {"type": "appStoreVersionLocalizations", "id": loc}},
                "image": {"data": {"type": "appAssetLibraryImages", "id": image}}}}})["data"]
        print(f"  placement {placed['id']}: {placed['attributes'].get('state')}")


if __name__ == "__main__":
    main()
