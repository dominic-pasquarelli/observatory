#!/usr/bin/env python3
"""Stage a trusted Observatory browser update. Requires Python 3.11+."""
from __future__ import annotations

import argparse
import hashlib
import io
import json
import os
import re
import sys
import tempfile
from pathlib import Path
from zipfile import BadZipFile, ZIP_DEFLATED, ZipFile, ZipInfo

WEB_API = 1
BROWSER_ZIP = "browser.zip"
BROWSER_MANIFEST = "browser.json"
BROWSER_ASSETS = (
    "index.html", "app.css", "app.js", "protocol.js", "feed.js", "camera.js", "overlay.js", "panels.js",
    "navigation.js", "navigation-geometry.js", "navigation-draw.js", "approach-legs.js", "navigation-areas.js", "navigation-controls.js", "procedure-draw.js", "procedure-editor.js", "airfields-panel.js", "procedures.js",
    "trail-camera.js", "flight-instruments.js", "relief.js", "relief-mesh.js", "relief-jobs.js", "relief-worker.js",
    "overhead.js", "airship-top.js", "web-update.js", "terrain-schedule.js", "ship-controls.js", "panel-dom.js", "map-pick.js", "area-survey.js",
    "terrain-detail.js", "terrain-store.js", "chart-svg.js", "chart-viewer.js", "map-edit.js", "map-editor.js",
    "seed-tiles.js", "seed-palette.js", "seed-client.js", "seed-explorer.js", "seed-panel.js",
)
MAX_BUNDLE_BYTES = 2 * 1024 * 1024
MAX_ASSET_BYTES = 1024 * 1024
MAX_MANIFEST_BYTES = 4096
VERSION = re.compile(r"[A-Za-z0-9][A-Za-z0-9._+-]{0,99}")
CHECKSUM = re.compile(r"([0-9a-f]{64})  browser\.zip\n?")


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def write_zip_file(archive: ZipFile, name: str, data: bytes) -> None:
    entry = ZipInfo(name, (1980, 1, 1, 0, 0, 0))
    entry.create_system = 3
    entry.external_attr = 0o100644 << 16
    entry.compress_type = ZIP_DEFLATED
    archive.writestr(entry, data)


def read_zip_file(archive: ZipFile, name: str, maximum: int) -> bytes:
    entry = archive.getinfo(name)
    if not 0 < entry.file_size <= maximum:
        raise ValueError(f"Invalid size for browser asset {name}")
    with archive.open(entry) as source:
        data = source.read(maximum + 1)
        if len(data) != entry.file_size:
            raise ValueError(f"Invalid size for browser asset {name}")
        return data


def browser_bundle(jar: Path, version: str) -> bytes:
    prefix = "observatory-map/"
    with ZipFile(jar) as archive:
        names = [entry.filename[len(prefix):] for entry in archive.infolist()
                 if entry.filename.startswith(prefix) and not entry.is_dir()]
        if sorted(names) != sorted(BROWSER_ASSETS):
            raise ValueError("JAR browser assets do not match the supported map API")
        if sum(archive.getinfo(prefix + name).file_size for name in names) > MAX_BUNDLE_BYTES:
            raise ValueError("Browser assets exceed the map bundle size limit")
        files = {name: read_zip_file(archive, prefix + name, MAX_ASSET_BYTES) for name in BROWSER_ASSETS}
    manifest = {"schemaVersion": 1, "apiVersion": WEB_API, "version": version,
                "files": {name: sha256(data) for name, data in files.items()}}
    stream = io.BytesIO()
    with ZipFile(stream, "w") as archive:
        write_zip_file(archive, BROWSER_MANIFEST, (json.dumps(manifest, sort_keys=True) + "\n").encode("utf-8"))
        for name, data in sorted(files.items()):
            write_zip_file(archive, name, data)
    payload = stream.getvalue()
    verify_browser_bundle(payload)
    return payload


def unique_json_object(pairs: list[tuple[str, object]]) -> dict:
    value = dict(pairs)
    if len(value) != len(pairs):
        raise ValueError("Browser manifest contains duplicate keys")
    return value


def verify_browser_bundle(payload: bytes) -> str:
    if len(payload) > MAX_BUNDLE_BYTES:
        raise ValueError("Browser ZIP exceeds the map bundle size limit")
    with ZipFile(io.BytesIO(payload)) as archive:
        entries = archive.infolist()
        if sorted(entry.filename for entry in entries) != sorted((BROWSER_MANIFEST, *BROWSER_ASSETS)):
            raise ValueError("Invalid browser ZIP entries")
        if sum(entry.file_size for entry in entries) > MAX_BUNDLE_BYTES:
            raise ValueError("Browser assets exceed the map bundle size limit")
        manifest = json.loads(read_zip_file(archive, BROWSER_MANIFEST, MAX_MANIFEST_BYTES).decode("utf-8"),
                              object_pairs_hook=unique_json_object)
        if (not isinstance(manifest, dict) or manifest.keys() != {"schemaVersion", "apiVersion", "version", "files"}
                or type(manifest["schemaVersion"]) is not int or manifest["schemaVersion"] != 1
                or type(manifest["apiVersion"]) is not int or manifest["apiVersion"] != WEB_API
                or not isinstance(manifest["version"], str) or not VERSION.fullmatch(manifest["version"])
                or not isinstance(manifest["files"], dict) or manifest["files"].keys() != set(BROWSER_ASSETS)):
            raise ValueError("Unsupported browser manifest")
        for name in BROWSER_ASSETS:
            data = read_zip_file(archive, name, MAX_ASSET_BYTES)
            data.decode("utf-8")
            if manifest["files"][name] != sha256(data):
                raise ValueError(f"Browser asset checksum mismatch for {name}")
    return manifest["version"]


def stage_browser_bundle(bundle: Path, profile: Path, what_if: bool = False) -> tuple[str, Path]:
    if not profile.is_absolute() or not (profile / "mods").is_dir():
        raise ValueError("Select the absolute path to a Minecraft installation with a mods directory")
    config = profile.resolve() / "config"
    destination = config / "observatory-map" / BROWSER_ZIP
    for path in (config, destination.parent, destination):
        if path.is_symlink():
            raise ValueError(f"Choose a Minecraft config path without symbolic links: {path}")
    with (bundle / "SHA256SUMS").open(encoding="ascii", newline=None) as source:
        checksum = CHECKSUM.fullmatch(source.read(256))
    with (bundle / BROWSER_ZIP).open("rb") as source:
        payload = source.read(MAX_BUNDLE_BYTES + 1)
    if checksum is None or len(payload) > MAX_BUNDLE_BYTES or sha256(payload) != checksum[1]:
        raise ValueError("Browser ZIP checksum mismatch")
    version = verify_browser_bundle(payload)
    if not what_if:
        destination.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.NamedTemporaryFile(dir=destination.parent, suffix=".tmp", delete=False) as staged:
            temporary = Path(staged.name)
            try:
                staged.write(payload)
                staged.close()
                os.replace(temporary, destination)
            finally:
                temporary.unlink(missing_ok=True)
    return version, destination


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--profile", type=Path, required=True, help="Absolute path to the Minecraft game directory")
    parser.add_argument("--what-if", action="store_true", help="Verify the bundle without writing anything")
    options = parser.parse_args()
    try:
        version, destination = stage_browser_bundle(Path(__file__).resolve().parent, options.profile, options.what_if)
        if options.what_if:
            print(f"Would stage Observatory map {version} at {destination}")
        else:
            print(f"Staged Observatory map {version} at {destination}")
            print("Open Settings and choose Apply update in the management browser link, or run /observatory_map reload.")
        return 0
    except (ValueError, OSError, KeyError, BadZipFile, RuntimeError, NotImplementedError) as error:
        print(f"Map staging failed: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
