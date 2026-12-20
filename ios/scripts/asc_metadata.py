#!/usr/bin/env python3
"""Push store_listing/ios_metadata.md to the App Store version in App Store Connect.

Reads the ASC API key from ASC_KEY_ID / ASC_ISSUER_ID / ASC_KEY_PATH (a .p8 file). Needs the
`cryptography` package. Never submits for review: it only fills metadata, review notes and the
attached build, so a human still presses "Add for Review".

    asc_metadata.py --version 1.0.0 --build 22            # dry run: print what would change
    asc_metadata.py --version 1.0.0 --build 22 --apply

Things the API cannot set (App Privacy label, EU trader status) stay manual in the web UI.
"""
import argparse
import base64
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec, utils

API = "https://api.appstoreconnect.apple.com"
BUNDLE_ID = "world.yemyat.slicepilot"
LOCALE = "en-US"


def token():
    def b64(b):
        return base64.urlsafe_b64encode(b).rstrip(b"=")

    with open(os.environ["ASC_KEY_PATH"], "rb") as fh:
        key = serialization.load_pem_private_key(fh.read(), None)
    head = b64(json.dumps({"alg": "ES256", "kid": os.environ["ASC_KEY_ID"], "typ": "JWT"}).encode())
    now = int(time.time())
    claims = {"iss": os.environ["ASC_ISSUER_ID"], "iat": now, "exp": now + 900, "aud": "appstoreconnect-v1"}
    body = b64(json.dumps(claims).encode())
    r, s = utils.decode_dss_signature(key.sign(head + b"." + body, ec.ECDSA(hashes.SHA256())))
    return (head + b"." + body + b"." + b64(r.to_bytes(32, "big") + s.to_bytes(32, "big"))).decode()


class Asc:
    def __init__(self, apply):
        self.tok = token()
        self.apply = apply

    def call(self, method, path, body=None):
        if method != "GET" and not self.apply:
            print(f"[dry-run] {method} {path}\n  {json.dumps(body)[:400]}")
            return {}
        req = urllib.request.Request(
            API + path,
            method=method,
            data=json.dumps(body).encode() if body is not None else None,
            headers={"Authorization": "Bearer " + self.tok, "Content-Type": "application/json"},
        )
        try:
            with urllib.request.urlopen(req) as resp:
                raw = resp.read()
                return json.loads(raw) if raw else {}
        except urllib.error.HTTPError as e:
            sys.exit(f"{method} {path} -> HTTP {e.code}: {e.read().decode()[:800]}")


def parse_metadata(path):
    text = open(path, encoding="utf-8").read()

    def section(title):
        m = re.search(r"^## " + re.escape(title) + r"[^\n]*\n(.*?)(?=^## |\Z)", text, re.S | re.M)
        if not m:
            sys.exit(f"missing section: {title}")
        return m.group(1).strip()

    table = dict(re.findall(r"^\| \*\*(.+?)\*\*[^|]*\| (.+?) \|$", text, re.M))

    def field(name):
        return table[name].strip("`").strip()

    review = section("App Review Information")
    notes = "\n".join(
        line[2:] if line.startswith("> ") else line[1:] for line in review.splitlines() if line.startswith(">")
    )
    notes = notes.replace("**", "").strip()
    return {
        "subtitle": field("Subtitle"),
        "privacyPolicyUrl": field("Privacy Policy URL"),
        "supportUrl": field("Support URL"),
        "marketingUrl": field("Marketing URL"),
        "copyright": field("Copyright"),
        "promotionalText": section("Promotional Text"),
        "keywords": section("Keywords"),
        "description": section("Description"),
        "notes": notes,
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--metadata", default="store_listing/ios_metadata.md")
    ap.add_argument("--locale", default=LOCALE, help="App Store Connect locale (e.g. en-US, de-DE, fr-FR, es-ES, it, ru)")
    ap.add_argument("--version", required=True, help="marketing version, must match the build")
    ap.add_argument("--build", required=True, help="CFBundleVersion of the build to attach")
    ap.add_argument("--contact-first", default="Ye Myat")
    ap.add_argument("--contact-last", default="Thu")
    ap.add_argument("--contact-email", default="thu.yemyat@gmail.com")
    ap.add_argument("--contact-phone", default=None)
    ap.add_argument("--apply", action="store_true")
    a = ap.parse_args()

    md = parse_metadata(a.metadata)
    limits = {"subtitle": 30, "promotionalText": 170, "keywords": 100, "description": 4000, "notes": 4000}
    for k, n in limits.items():
        if len(md[k]) > n:
            sys.exit(f"{k} is {len(md[k])} chars, limit {n}")
    if "YE3D" in json.dumps(md):
        sys.exit("YE3D must never appear in store copy")

    asc = Asc(a.apply)
    app = asc.call("GET", f"/v1/apps?filter[bundleId]={BUNDLE_ID}")["data"][0]
    aid = app["id"]

    versions = asc.call("GET", f"/v1/apps/{aid}/appStoreVersions?filter[platform]=IOS")["data"]
    editable = [v for v in versions if v["attributes"]["appStoreState"] == "PREPARE_FOR_SUBMISSION"]
    if not editable:
        sys.exit("no iOS version in PREPARE_FOR_SUBMISSION")
    ver = editable[0]
    vid = ver["id"]

    builds = asc.call("GET", f"/v1/builds?filter[app]={aid}&filter[version]={a.build}&include=preReleaseVersion")
    if not builds["data"]:
        sys.exit(f"build {a.build} not found")
    build = builds["data"][0]
    pre = [x["attributes"]["version"] for x in builds.get("included", [])]
    if pre != [a.version]:
        sys.exit(f"build {a.build} is marketing version {pre}, not {a.version}")
    if build["attributes"]["processingState"] != "VALID" or build["attributes"].get("expired"):
        sys.exit(f"build {a.build} is not usable: {build['attributes']['processingState']}")

    asc.call("PATCH", f"/v1/appStoreVersions/{vid}", {"data": {"type": "appStoreVersions", "id": vid, "attributes": {
        "versionString": a.version, "copyright": md["copyright"]}}})

    vlocs = [x for x in asc.call("GET", f"/v1/appStoreVersions/{vid}/appStoreVersionLocalizations")["data"]
             if x["attributes"]["locale"] == a.locale]
    vloc_attrs = {k: md[k] for k in ("description", "keywords", "promotionalText", "supportUrl", "marketingUrl")}
    if vlocs:
        asc.call("PATCH", f"/v1/appStoreVersionLocalizations/{vlocs[0]['id']}", {"data": {
            "type": "appStoreVersionLocalizations", "id": vlocs[0]["id"], "attributes": vloc_attrs}})
    else:
        asc.call("POST", "/v1/appStoreVersionLocalizations", {"data": {
            "type": "appStoreVersionLocalizations",
            "attributes": {"locale": a.locale, **vloc_attrs},
            "relationships": {"appStoreVersion": {"data": {"type": "appStoreVersions", "id": vid}}}}})

    info = [i for i in asc.call("GET", f"/v1/apps/{aid}/appInfos")["data"]
            if i["attributes"].get("appStoreState") != "READY_FOR_SALE"][0]
    ilocs = [x for x in asc.call("GET", f"/v1/appInfos/{info['id']}/appInfoLocalizations")["data"]
             if x["attributes"]["locale"] == a.locale]
    iloc_attrs = {"subtitle": md["subtitle"], "privacyPolicyUrl": md["privacyPolicyUrl"]}
    if ilocs:
        asc.call("PATCH", f"/v1/appInfoLocalizations/{ilocs[0]['id']}", {"data": {
            "type": "appInfoLocalizations", "id": ilocs[0]["id"], "attributes": iloc_attrs}})
    else:
        asc.call("POST", "/v1/appInfoLocalizations", {"data": {
            "type": "appInfoLocalizations",
            "attributes": {"locale": a.locale, "name": "SlicePilot", **iloc_attrs},
            "relationships": {"appInfo": {"data": {"type": "appInfos", "id": info["id"]}}}}})
    asc.call("PATCH", f"/v1/appInfos/{info['id']}", {"data": {"type": "appInfos", "id": info["id"], "relationships": {
        "primaryCategory": {"data": {"type": "appCategories", "id": "UTILITIES"}},
        "secondaryCategory": {"data": {"type": "appCategories", "id": "GRAPHICS_AND_DESIGN"}}}}})

    asc.call("PATCH", f"/v1/appStoreVersions/{vid}/relationships/build", {"data": {"type": "builds", "id": build["id"]}})

    # ASC refuses a review contact without a phone number in +<country code> form.
    if not a.contact_phone:
        print("skipped review contact + notes: pass --contact-phone '+<country> <number>'")
        print(("applied" if a.apply else "dry run done") + f": version {a.version}, build {a.build}, app {aid}")
        return
    review_attrs = {"contactFirstName": a.contact_first, "contactLastName": a.contact_last,
                    "contactEmail": a.contact_email, "contactPhone": a.contact_phone,
                    "notes": md["notes"], "demoAccountRequired": False}
    existing = asc.call("GET", f"/v1/appStoreVersions/{vid}/appStoreReviewDetail").get("data")
    if existing:
        asc.call("PATCH", f"/v1/appStoreReviewDetails/{existing['id']}", {"data": {
            "type": "appStoreReviewDetails", "id": existing["id"], "attributes": review_attrs}})
    else:
        asc.call("POST", "/v1/appStoreReviewDetails", {"data": {"type": "appStoreReviewDetails",
            "attributes": review_attrs,
            "relationships": {"appStoreVersion": {"data": {"type": "appStoreVersions", "id": vid}}}}})

    print(("applied" if a.apply else "dry run done") + f": version {a.version}, build {a.build}, app {aid}")


if __name__ == "__main__":
    main()
