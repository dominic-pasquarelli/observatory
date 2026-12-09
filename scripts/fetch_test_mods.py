#!/usr/bin/env python3
"""Download pinned third-party mods for local compatibility tests.

The jars go to a build directory and never into source control. Each file is
checked against the SHA-512 that Modrinth publishes for it. Required
dependencies are resolved for NeoForge 1.21.1 and reported, so a pin can be
added for any that should not float.

    python3 scripts/fetch_test_mods.py --set palette --output build/test-mods/palette
"""

from __future__ import annotations

import argparse
import hashlib
import json
import sys
import urllib.parse
import urllib.request
from pathlib import Path

API = "https://api.modrinth.com/v2"
GAME_VERSION = "1.21.1"
LOADER = "neoforge"
USER_AGENT = "observatory-test-mod-fetch"

# Each set names Modrinth project slugs and exact version numbers. A version of
# None takes the newest file for the target; the script prints what it chose.
SETS = {
    "palette": {
        "create": "6.0.10+mc1.21.1",
        "create-aeronautics": "1.3.2+mc1.21.1",
        "sable": "2.0.6+mc1.21.1",
        "chipped": "4.0.2",
        "rechiseled": "1.2.6-neoforge-mc1.21",
        "athena-ctm": "4.0.6",
        "resourceful-lib": "3.0.12",
        "supermartijn642s-config-lib": "1.1.8-neoforge-mc1.21",
        "supermartijn642s-core-lib": "1.1.27-neoforge-mc1.21",
        "fusion-connected-textures": "1.3.17-neoforge-mc1.21.1",
    },
}


def get_json(path: str, query: dict[str, str] | None = None):
    url = API + path + ("?" + urllib.parse.urlencode(query) if query else "")
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(request, timeout=60) as response:
        return json.load(response)


def versions(project: str) -> list[dict]:
    return get_json(f"/project/{project}/version", {
        "loaders": json.dumps([LOADER]),
        "game_versions": json.dumps([GAME_VERSION]),
    })


def choose(project: str, wanted: str | None) -> dict:
    candidates = versions(project)
    if not candidates:
        raise SystemExit(f"{project}: no {LOADER} {GAME_VERSION} file on Modrinth")
    if wanted is None:
        return candidates[0]
    for version in candidates:
        if version["version_number"] == wanted:
            return version
    raise SystemExit(f"{project}: version {wanted} not found")


def download(version: dict, output: Path) -> Path:
    file = next((f for f in version["files"] if f["primary"]), version["files"][0])
    target = output / file["filename"]
    expected = file["hashes"]["sha512"]
    if target.exists() and hashlib.sha512(target.read_bytes()).hexdigest() == expected:
        return target
    request = urllib.request.Request(file["url"], headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(request, timeout=300) as response:
        data = response.read()
    if hashlib.sha512(data).hexdigest() != expected:
        raise SystemExit(f"{file['filename']}: SHA-512 does not match Modrinth's record")
    temporary = target.with_suffix(".part")
    temporary.write_bytes(data)
    temporary.replace(target)
    return target


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--set", choices=sorted(SETS), required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)

    pending = [(project, wanted) for project, wanted in SETS[args.set].items()]
    seen: set[str] = set()
    chosen = []
    while pending:
        project, wanted = pending.pop(0)
        version = choose(project, wanted)
        if version["project_id"] in seen:
            continue
        seen.add(version["project_id"])
        path = download(version, args.output)
        pinned = "pinned" if wanted else "newest, unpinned"
        chosen.append(f"{project} {version['version_number']} ({pinned}) -> {path.name}")
        for dependency in version["dependencies"]:
            if dependency["dependency_type"] != "required":
                continue
            if dependency.get("project_id") in seen:
                continue
            slug = get_json(f"/project/{dependency['project_id']}")["slug"]
            pending.append((slug, None))
    print("\n".join(chosen))
    return 0


if __name__ == "__main__":
    sys.exit(main())
