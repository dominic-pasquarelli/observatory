#!/usr/bin/env python3
"""Preview or submit a verified Observatory build to CurseForge for manual release."""
from __future__ import annotations

import argparse
import json
import os
import re
import sys
from pathlib import Path
from urllib.request import HTTPRedirectHandler, Request, build_opener
from uuid import uuid4
from zipfile import BadZipFile

from package_build import MINECRAFT, digest, verify_jar

API = "https://minecraft.curseforge.com/api"
GAME_VERSION_NAMES = (MINECRAFT, "NeoForge", "Client", "Server")
RELEASE_TYPES = ("alpha", "beta", "release")


def verify_run(run, repository: str, run_id: int) -> str:
    checks = {
        "id": run_id,
        "event": "push",
        "status": "completed",
        "conclusion": "success",
        "head_branch": "main",
        "path": ".github/workflows/build.yml",
    }
    if not isinstance(run, dict) or any(run.get(key) != value for key, value in checks.items()):
        raise ValueError("Select a successful Observatory main-branch push build")
    head_repo = run.get("head_repository") or {}
    sha = run.get("head_sha", "")
    if head_repo.get("full_name", "").casefold() != repository.casefold() or not re.fullmatch(r"[0-9a-f]{40}", sha):
        raise ValueError("The build must have a commit in this Observatory repository")
    return sha


def verified_jar(bundle: Path, commit: str, version: str) -> Path:
    metadata_path = bundle / "build-metadata.json"
    metadata = json.loads(metadata_path.read_text(encoding="utf-8"))
    jar_name = metadata.get("jar", "")
    if not re.fullmatch(r"observatory-1\.21\.1-neoforge-[A-Za-z0-9][A-Za-z0-9._+-]{0,99}\.jar", jar_name):
        raise ValueError("Unexpected Observatory JAR filename")
    jar = bundle / jar_name
    if jar_name != f"observatory-1.21.1-neoforge-{version}.jar" or metadata.get("schemaVersion") != 1:
        raise ValueError("Artifact filename or schema does not match the requested version")
    if metadata.get("commit") != commit or not re.fullmatch(r"[0-9a-f]{40}", commit):
        raise ValueError("Artifact commit does not match the verified build run")
    checksums = {}
    for line in (bundle / "SHA256SUMS").read_text(encoding="ascii").splitlines():
        match = re.fullmatch(r"([0-9a-f]{64})  ([A-Za-z0-9][A-Za-z0-9._+-]*)", line)
        if match is None or match[2] in checksums:
            raise ValueError("Invalid or duplicate checksum entry")
        checksums[match[2]] = match[1]
    jar_hash = digest(jar)
    if (checksums.get(jar_name) != jar_hash or metadata.get("sha256") != jar_hash
            or checksums.get(metadata_path.name) != digest(metadata_path)):
        raise ValueError("Artifact checksum mismatch")
    details = verify_jar(jar)
    if details["modVersion"] != version or any(metadata.get(key) != value for key, value in details.items()):
        raise ValueError("Artifact metadata does not match the verified Observatory JAR")
    return jar


def upload_metadata(game_versions, version: str, release_type: str, changelog: str, commit: str) -> dict:
    game_version_ids = []
    for name in GAME_VERSION_NAMES:
        matches = [item["id"] for item in game_versions if item.get("name") == name]
        if len(matches) != 1 or type(matches[0]) is not int or matches[0] <= 0:
            raise ValueError(f"CurseForge did not provide one game version ID for {name}")
        game_version_ids.append(matches[0])
    return {**release_metadata(version, release_type, changelog, commit), "gameVersions": game_version_ids}


def release_metadata(version: str, release_type: str, changelog: str, commit: str) -> dict:
    return {
        "displayName": f"Observatory {version} for NeoForge {MINECRAFT}",
        "changelog": changelog.strip() or f"Observatory {version}. Built from `{commit}`.",
        "changelogType": "markdown",
        "releaseType": release_type,
        "isMarkedForManualRelease": True,
    }


class NoRedirect(HTTPRedirectHandler):
    """Keep the author token scoped to the documented API host."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def request_json(path: str, token: str, body=None, content_type=None):
    headers = {"X-Api-Token": token, "Accept": "application/json", "User-Agent": "Observatory-Release"}
    if content_type:
        headers["Content-Type"] = content_type
    with build_opener(NoRedirect()).open(Request(API + path, data=body, headers=headers), timeout=60) as response:
        return json.load(response)


def submit(jar: Path, project_id: str, token: str, metadata: dict) -> int:
    boundary = uuid4().hex
    body = b"".join((
        f'--{boundary}\r\nContent-Disposition: form-data; name="metadata"\r\n'
        'Content-Type: application/json\r\n\r\n'.encode("ascii"),
        json.dumps(metadata).encode("utf-8"),
        f'\r\n--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{jar.name}"\r\n'
        'Content-Type: application/java-archive\r\n\r\n'.encode("ascii"),
        jar.read_bytes(),
        f"\r\n--{boundary}--\r\n".encode("ascii"),
    ))
    response = request_json(f"/projects/{project_id}/upload-file", token, body,
                            f"multipart/form-data; boundary={boundary}")
    file_id = response.get("id")
    if type(file_id) is not int or file_id <= 0:
        raise ValueError("CurseForge did not return a file ID. Check the author dashboard before retrying.")
    return file_id


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    verify = commands.add_parser("verify-run")
    verify.add_argument("run_json", type=Path)
    verify.add_argument("repository")
    verify.add_argument("run_id", type=int)
    for name in ("preview", "upload"):
        prepare = commands.add_parser(name)
        prepare.add_argument("bundle", type=Path)
        prepare.add_argument("commit")
        prepare.add_argument("version")
        prepare.add_argument("release_type", choices=RELEASE_TYPES)
    args = parser.parse_args()
    try:
        if args.command == "verify-run":
            print(verify_run(json.loads(args.run_json.read_text(encoding="utf-8")), args.repository, args.run_id))
        else:
            jar = verified_jar(args.bundle, args.commit, args.version)
            changelog = os.environ.get("CURSEFORGE_CHANGELOG", "")
            if args.command == "preview":
                print(json.dumps({
                    "jar": jar.name,
                    "sha256": digest(jar),
                    "commit": args.commit,
                    "gameVersionNames": GAME_VERSION_NAMES,
                    **release_metadata(args.version, args.release_type, changelog, args.commit),
                }, indent=2))
                return 0
            project_id = os.environ.get("CURSEFORGE_PROJECT_ID", "")
            token = os.environ.get("CURSEFORGE_UPLOAD_TOKEN", "").strip()
            if not re.fullmatch(r"[1-9][0-9]{0,9}", project_id) or not token:
                raise ValueError("Set CURSEFORGE_PROJECT_ID and CURSEFORGE_UPLOAD_TOKEN in GitHub Actions")
            metadata = upload_metadata(request_json("/game/versions", token), args.version,
                                       args.release_type, changelog, args.commit)
            file_id = submit(jar, project_id, token, metadata)
            print(f"CurseForge file {file_id} submitted to project {project_id} for review and manual release.")
        return 0
    except (OSError, ValueError, TypeError, KeyError, AttributeError, BadZipFile) as error:
        print(f"CurseForge submission stopped: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
