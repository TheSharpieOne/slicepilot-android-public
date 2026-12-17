#!/usr/bin/env python3
"""Bundle the OrcaSlicer `include` templates that the bundled vendor profiles reference.

OrcaSlicer profiles (Bambu Lab since the 2026-09 BambuStudio sync, some Prusa filaments) keep
their machine G-code and per-variant filament settings in non-instantiable "template" presets
that other presets name in an `include` list. The engine layers them between the parent
(`inherits`) and the preset's own keys (src/libslic3r/PresetBundle.cpp, port of OrcaSlicer
2b602943a5). A template missing from the bundle silently leaves its includers on the generic
`fdm_machine_common` G-code, so this script fetches every referenced template from upstream at
the commit the vendor was copied from, writes it next to the vendor's other presets, and lists
it first in the vendor index so it loads before anything that includes it.

Usage:
    scripts/sync_profile_templates.py --vendor BBL=b4e9047de5 --vendor Prusa=c2cfaf3759

Both profile trees (Android assets and the iOS SliceKit resources) are updated identically.
"""

from __future__ import annotations

import argparse
import json
import sys
import urllib.parse
import urllib.request
from collections import OrderedDict
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
PROFILE_TREES = [
    REPO_ROOT / "android/app/src/main/assets/profiles",
    REPO_ROOT / "ios/Sources/SliceKit/Resources/profiles",
]
UPSTREAM_RAW = "https://raw.githubusercontent.com/SoftFever/OrcaSlicer/{ref}/resources/profiles/{path}"
LIST_FOR_TYPE = {"machine": "machine_list", "filament": "filament_list", "process": "process_list"}


def fetch_json(ref: str, path: str) -> OrderedDict:
    url = UPSTREAM_RAW.format(ref=ref, path=urllib.parse.quote(path))
    with urllib.request.urlopen(url, timeout=60) as resp:  # noqa: S310 - fixed https host
        return json.loads(resp.read().decode("utf-8"), object_pairs_hook=OrderedDict)


def referenced_includes(vendor_dir: Path) -> set[str]:
    names: set[str] = set()
    for path in vendor_dir.rglob("*.json"):
        data = json.loads(path.read_text(encoding="utf-8"))
        inc = data.get("include")
        if isinstance(inc, str):
            names.add(inc)
        elif isinstance(inc, list):
            names.update(x for x in inc if isinstance(x, str))
    return names


def bundled_names(vendor_dir: Path) -> set[str]:
    return {
        json.loads(p.read_text(encoding="utf-8")).get("name", "")
        for p in vendor_dir.rglob("*.json")
    }


def sync_vendor(vendor: str, ref: str) -> int:
    primary = PROFILE_TREES[0]
    vendor_dir = primary / vendor
    wanted = referenced_includes(vendor_dir) - bundled_names(vendor_dir)
    if not wanted:
        print(f"{vendor}: every include target is already bundled")
        return 0

    upstream_index = fetch_json(ref, f"{vendor}.json")
    by_name = {
        entry["name"]: (list_key, entry)
        for list_key in LIST_FOR_TYPE.values()
        for entry in upstream_index.get(list_key, [])
    }
    missing = sorted(n for n in wanted if n not in by_name)
    if missing:
        print(f"{vendor}: upstream {ref} has no index entry for {missing}", file=sys.stderr)
        return 1

    new_entries: dict[str, list[OrderedDict]] = {}
    files: dict[str, str] = {}
    for name in sorted(wanted):
        list_key, entry = by_name[name]
        data = fetch_json(ref, f"{vendor}/{entry['sub_path']}")
        if data.get("instantiation", "false") != "false" or data.get("name") != name:
            print(f"{vendor}: {name} is not a plain template upstream", file=sys.stderr)
            return 1
        files[entry["sub_path"]] = json.dumps(data, indent=4, ensure_ascii=False) + "\n"
        new_entries.setdefault(list_key, []).append(
            OrderedDict([("name", name), ("sub_path", entry["sub_path"])])
        )

    # iOS profiles is a symlink to the Android assets today; resolve so one tree is written once.
    for tree in dict.fromkeys(t.resolve() for t in PROFILE_TREES):
        for sub_path, text in files.items():
            dest = tree / vendor / sub_path
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_text(text, encoding="utf-8")
        index_path = tree / f"{vendor}.json"
        index = json.loads(index_path.read_text(encoding="utf-8"), object_pairs_hook=OrderedDict)
        for list_key, entries in new_entries.items():
            existing = [e for e in index.get(list_key, []) if e["name"] not in wanted]
            # Templates first: the loader resolves includes against presets already loaded.
            index[list_key] = entries + existing
        index_path.write_text(json.dumps(index, indent=4, ensure_ascii=False) + "\n", encoding="utf-8")

    counts = ", ".join(f"{k}: {len(v)}" for k, v in new_entries.items())
    print(f"{vendor}: bundled {len(files)} templates from {ref} ({counts})")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--vendor", action="append", required=True, metavar="NAME=REF",
                        help="vendor directory and the upstream OrcaSlicer commit it was copied from")
    args = parser.parse_args()
    status = 0
    for spec in args.vendor:
        vendor, _, ref = spec.partition("=")
        if not vendor or not ref:
            parser.error(f"expected NAME=REF, got {spec!r}")
        status |= sync_vendor(vendor, ref)
    return status


if __name__ == "__main__":
    sys.exit(main())
