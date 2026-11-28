"""Validate author submission inputs and request shape without a CurseForge account."""
import importlib.util
import io
import json
import os
import sys
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import patch
from zipfile import ZipFile

from test_package_build import MANIFEST, TOML, SCRIPT, package_build

spec = importlib.util.spec_from_file_location("curseforge_upload", SCRIPT.with_name("curseforge_upload.py"))
curseforge = importlib.util.module_from_spec(spec)
with patch.dict("sys.modules", {"package_build": package_build}):
    spec.loader.exec_module(curseforge)

VERSION = "0.1.0-alpha.1"
COMMIT = "a" * 40
REPOSITORY = "example/observatory"


class CurseForgeUploadTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        root = Path(temporary.name)
        jar = root / f"observatory-1.21.1-neoforge-{VERSION}.jar"
        with ZipFile(jar, "w") as archive:
            archive.writestr("META-INF/neoforge.mods.toml", TOML)
            archive.writestr("META-INF/MANIFEST.MF", MANIFEST)
        self.bundle = root / "bundle"
        package_build.package(jar, self.bundle, COMMIT)
        self.jar = self.bundle / jar.name

    def test_enforces_build_run_workflow_branch_event_and_repository(self):
        run = {"id": 41, "event": "push", "status": "completed", "conclusion": "success",
               "head_branch": "main", "path": ".github/workflows/build.yml", "head_sha": COMMIT,
               "head_repository": {"full_name": REPOSITORY}}
        self.assertEqual(curseforge.verify_run(run, REPOSITORY, 41), COMMIT)
        for key, value in {"event": "pull_request", "head_branch": "other", "conclusion": "failure",
                           "path": ".github/workflows/other.yml", "head_sha": "abc",
                           "head_repository": {"full_name": "fork/observatory"}}.items():
            with self.subTest(key=key), self.assertRaises(ValueError):
                curseforge.verify_run({**run, key: value}, REPOSITORY, 41)

    def test_verifies_build_and_rejects_both_wrong_version_and_commit(self):
        self.assertEqual(curseforge.verified_jar(self.bundle, COMMIT, VERSION), self.jar)
        with self.assertRaisesRegex(ValueError, "version"):
            curseforge.verified_jar(self.bundle, COMMIT, "0.1.0-alpha.2")
        with self.assertRaisesRegex(ValueError, "commit"):
            curseforge.verified_jar(self.bundle, "e" * 40, VERSION)

    def test_rejects_jar_or_manifest_checksum_changes(self):
        metadata_path = self.bundle / "build-metadata.json"
        metadata = metadata_path.read_bytes()
        metadata_path.write_bytes(metadata + b"\n")
        with self.assertRaisesRegex(ValueError, "checksum"):
            curseforge.verified_jar(self.bundle, COMMIT, VERSION)
        metadata_path.write_bytes(metadata)
        self.jar.write_bytes(self.jar.read_bytes() + b"x")
        with self.assertRaisesRegex(ValueError, "checksum"):
            curseforge.verified_jar(self.bundle, COMMIT, VERSION)

    def test_preview_verifies_bundle_without_credentials_or_network(self):
        command = ["curseforge_upload.py", "preview", str(self.bundle), COMMIT, VERSION, "alpha"]
        output = io.StringIO()
        with (patch.object(sys, "argv", command), patch.dict(os.environ, {}, clear=True),
              patch.object(curseforge, "request_json") as request, redirect_stdout(output)):
            self.assertEqual(curseforge.main(), 0)
        request.assert_not_called()
        preview = json.loads(output.getvalue())
        self.assertEqual(preview["jar"], self.jar.name)
        self.assertEqual(preview["sha256"], package_build.digest(self.jar))
        self.assertEqual(preview["commit"], COMMIT)
        self.assertEqual(preview["gameVersionNames"], ["1.21.1", "NeoForge", "Client", "Server"])
        self.assertEqual(preview["releaseType"], "alpha")
        self.assertIs(preview["isMarkedForManualRelease"], True)

    def test_marks_all_channels_for_manual_release_and_sends_mod_jar_only(self):
        game_versions = [{"name": name, "id": index} for index, name in
                         enumerate(("1.21.1", "NeoForge", "Client", "Server"), 1)]
        for channel in curseforge.RELEASE_TYPES:
            metadata = curseforge.upload_metadata(game_versions, VERSION, channel, "Test changelog", COMMIT)
            self.assertEqual(metadata["gameVersions"], [1, 2, 3, 4])
            self.assertEqual(metadata["releaseType"], channel)
            self.assertIs(metadata["isMarkedForManualRelease"], True)
            self.assertEqual(metadata["changelog"], "Test changelog")
        with self.assertRaisesRegex(ValueError, "Server"):
            curseforge.upload_metadata(game_versions[:-1], VERSION, "alpha", "", COMMIT)

        with patch.object(curseforge, "request_json", return_value={"id": 807}) as request:
            self.assertEqual(curseforge.submit(self.jar, "1245", "token", metadata), 807)
        path, token, body, content_type = request.call_args.args
        self.assertEqual((path, token), ("/projects/1245/upload-file", "token"))
        self.assertTrue(content_type.startswith("multipart/form-data; boundary="))
        self.assertIn(b'name="metadata"', body)
        self.assertIn(b'"isMarkedForManualRelease": true', body)
        self.assertIn(f'name="file"; filename="{self.jar.name}"'.encode(), body)
        self.assertIn(self.jar.read_bytes(), body)
        self.assertNotIn(b"Observatory-Updater.zip", body)
