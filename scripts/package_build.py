#!/usr/bin/env python3
"""Validate and bundle Observatory; Python 3.11+, no third-party packages."""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import shutil
import sys
import tomllib
from pathlib import Path
from zipfile import BadZipFile, ZIP_DEFLATED, ZipFile
from observatory_map_bundle import BROWSER_ZIP, WEB_API, browser_bundle, sha256, write_zip_file

MOD_ID = "observatory_debug"
MINECRAFT = "1.21.1"
NEOFORGE = "21.1.265"
UPDATER_FILES = (
    "Install-Observatory.ps1", "ObservatoryDistribution.psm1", "Update-Observatory.ps1",
    "Update-Observatory-Profile.ps1", "Update-Observatory.cmd", "Updater-README.txt",
)
INSTALLER_FILES = (
    "Install-Observatory.ps1", "ObservatoryDistribution.psm1", "Install-Observatory-Bundle.ps1",
    "Install-Observatory.cmd", "Install-README.txt",
)
INSTALLER_ZIP = "Observatory-Windows-Install.zip"
MAP_UPDATE_FILES = (
    "Stage-Observatory-Map.cmd", "Stage-Observatory-Map.ps1", "ObservatoryDistribution.psm1",
    "observatory_map_bundle.py", "Map-Update-README.txt",
)


def digest(path: Path) -> str:
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def read_manifest(text: str) -> dict[str, str]:
    # JAR manifests wrap long attributes onto continuation lines.
    lines: list[str] = []
    for line in text.replace("\r\n", "\n").split("\n"):
        if line.startswith(" ") and lines:
            lines[-1] += line[1:]
        else:
            lines.append(line)
    return dict(line.split(": ", 1) for line in lines if ": " in line)


def verify_jar(jar: Path) -> dict[str, str]:
    if not jar.is_file() or jar.suffix.lower() != ".jar":
        raise ValueError("Select an existing Observatory .jar file")
    with ZipFile(jar) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)):
            raise ValueError("Duplicate ZIP entries are not permitted")
        if any(name.startswith(("/", "\\")) or ".." in Path(name).parts for name in names):
            raise ValueError("Unsafe ZIP entry path")
        if any(name.endswith(".jar") or name.startswith(("net/minecraft/", "net/neoforged/"))
               or (name.endswith(".class") and not name.startswith("dev/observatory/")) for name in names):
            raise ValueError("Bundled platform code or third-party JARs are not permitted")
        metadata = tomllib.loads(archive.read("META-INF/neoforge.mods.toml").decode("utf-8"))
        manifest = read_manifest(archive.read("META-INF/MANIFEST.MF").decode("utf-8"))
    mods = metadata.get("mods", [])
    if len(mods) != 1 or mods[0].get("modId") != MOD_ID:
        raise ValueError("JAR must declare exactly the Observatory mod")
    dependencies = metadata.get("dependencies", {})
    if set(dependencies) != {MOD_ID}:
        raise ValueError("Unexpected dependency declaration owner")
    deps = dependencies[MOD_ID]
    if len(deps) != 2 or {dep.get("modId") for dep in deps} != {"minecraft", "neoforge"}:
        raise ValueError("Only Minecraft and NeoForge may be runtime dependencies")
    for dep in deps:
        if dep.get("type") != "required" or dep.get("side") != "BOTH":
            raise ValueError("Platform dependencies must be required on both sides")
    game_dependency = next(dep for dep in deps if dep["modId"] == "minecraft")
    if game_dependency.get("versionRange") != f"[{MINECRAFT}]":
        raise ValueError("Minecraft dependency must be pinned to 1.21.1")
    neo_dependency = next(dep for dep in deps if dep["modId"] == "neoforge")
    if neo_dependency.get("versionRange") != f"[{NEOFORGE},21.2)":
        raise ValueError("NeoForge dependency must start at the compiled target")
    version = mods[0].get("version")
    expected = {
        "Implementation-Title": "Observatory",
        "Implementation-Version": version,
        "Observatory-Minecraft": MINECRAFT,
        "Observatory-Loader": "neoforge",
        "Observatory-NeoForge": NEOFORGE,
    }
    if not isinstance(version, str) or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9.+_-]{0,99}", version):
        raise ValueError("Invalid or unexpanded mod version")
    if any(manifest.get(key) != value for key, value in expected.items()):
        raise ValueError("JAR manifest and mod metadata disagree")
    details = {"modId": MOD_ID, "modVersion": version, "minecraftVersion": MINECRAFT,
               "loader": "neoforge", "neoForgeVersion": NEOFORGE}
    if "Observatory-Web-API" in manifest:
        if manifest["Observatory-Web-API"] != str(WEB_API):
            raise ValueError("Unsupported browser API in JAR metadata")
        details["browserApiVersion"] = WEB_API
    return details


def write_windows_scripts(archive: ZipFile, names: tuple[str, ...]) -> None:
    for name in names:
        source = Path(__file__).with_name(name)
        if name.endswith(".cmd"):
            archive.writestr(name, source.read_text(encoding="ascii").replace("\n", "\r\n"))
        else:
            archive.write(source, name)


def write_map_update(path: Path, browser: bytes) -> None:
    with ZipFile(path, "w") as archive:
        for name in MAP_UPDATE_FILES:
            source = Path(__file__).with_name(name)
            text = source.read_text(encoding="utf-8")
            if name.endswith((".cmd", ".ps1", ".psm1")):
                text = text.replace("\n", "\r\n")
            write_zip_file(archive, name, text.encode("utf-8"))
        write_zip_file(archive, BROWSER_ZIP, browser)
        write_zip_file(archive, "SHA256SUMS", f"{sha256(browser)}  {BROWSER_ZIP}\n".encode("ascii"))


def package(jar: Path, output: Path, commit: str | None = None) -> dict:
    details = verify_jar(jar)
    if commit is not None and not re.fullmatch(r"[0-9a-fA-F]{40}", commit):
        raise ValueError("Commit must be a full 40-character Git commit SHA")
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._+-]*\.jar", jar.name):
        raise ValueError("JAR filename must be a safe basename")
    browser = browser_bundle(jar, details["modVersion"]) if "browserApiVersion" in details else None
    output.mkdir(parents=True, exist_ok=True)
    target = output / jar.name
    if target.resolve() != jar.resolve():
        shutil.copyfile(jar, target)
    metadata = {"schemaVersion": 1, **details, "jar": target.name,
                "sha256": digest(target), "commit": commit.lower() if commit else None}
    metadata_file = output / "build-metadata.json"
    metadata_file.write_text(json.dumps(metadata, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    bundle_hashes = f"{metadata['sha256']}  {target.name}\n{digest(metadata_file)}  {metadata_file.name}\n"

    updater = output / "Observatory-Updater.zip"
    with ZipFile(updater, "w", compression=ZIP_DEFLATED) as archive:
        write_windows_scripts(archive, UPDATER_FILES)
    installer = output / INSTALLER_ZIP
    with ZipFile(installer, "w", compression=ZIP_DEFLATED) as archive:
        write_windows_scripts(archive, INSTALLER_FILES)
        archive.write(target, target.name)
        archive.write(metadata_file, metadata_file.name)
        archive.writestr("SHA256SUMS", bundle_hashes)
    products = [updater, installer]
    if browser is not None:
        live_update = output / f"Observatory-{details['modVersion']}-Map-Update.zip"
        write_map_update(live_update, browser)
        products.append(live_update)
    (output / "SHA256SUMS").write_text(
        bundle_hashes + "".join(f"{digest(path)}  {path.name}\n" for path in products), encoding="ascii")
    return metadata


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path)
    parser.add_argument("--output-dir", type=Path, default=Path("build/distribution"))
    parser.add_argument("--commit")
    args = parser.parse_args()
    try:
        if args.jar is None:
            choices = [p for p in Path("build/libs").glob("observatory-1.21.1-neoforge-*.jar")
                       if not p.name.endswith(("-sources.jar", "-javadoc.jar"))]
            if len(choices) != 1:
                raise ValueError("Expected one distributable JAR; specify --jar explicitly")
            args.jar = choices[0]
        print(json.dumps(package(args.jar, args.output_dir, args.commit), indent=2))
        return 0
    except (ValueError, OSError, KeyError, BadZipFile, tomllib.TOMLDecodeError) as error:
        print(f"Packaging failed: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
