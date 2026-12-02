"""Stage map-only updates without touching a running game's mod JARs or save."""
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from zipfile import ZipFile

from test_installer import ps_literal
from test_package_build import MANIFEST, TOML, observatory_map_bundle as browser, package_build

PWSH = os.environ.get("OBSERVATORY_PWSH") or shutil.which("pwsh")


class StageBrowserBundleTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name).resolve()
        self.profile = self.root / "a test profile"
        mods = self.profile / "mods"
        mods.mkdir(parents=True)
        (mods / "observatory-old.jar").write_bytes(b"Existing Observatory JAR")
        (mods / "other-mod.jar").write_bytes(b"Unrelated JAR")
        (self.profile / "minecraftinstance.json").write_text(
            '{"minecraftVersion":"1.21.1","baseModLoader":{"name":"neoforge-21.1.265"}}', encoding="utf-8")
        world = self.profile / "saves" / "World"
        world.mkdir(parents=True)
        (world / "level.dat").write_bytes(b"Current world")
        self.bundle = self.root / "map package"
        self.bundle.mkdir()
        self.destination = self.profile / "config" / "observatory-map" / "browser.zip"
        self.package("0.1.0-alpha.36")

    def package(self, version):
        jar = self.root / "mod.jar"
        with ZipFile(jar, "w") as archive:
            archive.writestr("META-INF/MANIFEST.MF", MANIFEST.replace("0.1.0-alpha.1", version)
                             + "Observatory-Web-API: 1\n")
            archive.writestr("META-INF/neoforge.mods.toml", TOML.replace("0.1.0-alpha.1", version))
            for name in browser.BROWSER_ASSETS:
                archive.writestr(f"observatory-map/{name}", (name + version).encode())
        package_build.package(jar, self.root / "release")
        with ZipFile(self.root / "release" / f"Observatory-{version}-Map-Update.zip") as update:
            update.extractall(self.bundle)

    def files(self, *, without_destination=False):
        return {name.relative_to(self.profile): name.read_bytes() for name in self.profile.rglob("*")
                if name.is_file() and (not without_destination or name != self.destination)}

    def run_powershell(self, flags=""):
        code = "$ErrorActionPreference = 'Stop'\nfunction global:Get-CimInstance { throw 'Keep Minecraft running' }\n"
        code += "& " + ps_literal(self.bundle / "Stage-Observatory-Map.ps1")
        code += " -ProfilePath " + ps_literal(self.profile) + " -RequireCurseForge " + flags
        return subprocess.run([PWSH, "-NoLogo", "-NoProfile", "-NonInteractive", "-Command", code],
                              capture_output=True, text=True, timeout=30)

    def test_python_stage_replaces_only_the_browser_archive(self):
        original = self.files()
        self.assertEqual(browser.stage_browser_bundle(self.bundle, self.profile, what_if=True),
                         ("0.1.0-alpha.36", self.destination))
        self.assertEqual(original, self.files())
        browser.stage_browser_bundle(self.bundle, self.profile)
        self.assertEqual(self.destination.read_bytes(), (self.bundle / "browser.zip").read_bytes())
        self.package("0.1.0-alpha.37")
        browser.stage_browser_bundle(self.bundle, self.profile)
        self.assertEqual(browser.verify_browser_bundle(self.destination.read_bytes()), "0.1.0-alpha.37")
        self.assertEqual(original, self.files(without_destination=True))

    def test_invalid_asset_digest_leaves_staged_archive_untouched(self):
        browser.stage_browser_bundle(self.bundle, self.profile)
        original = self.files()
        archive_path = self.bundle / "browser.zip"
        with ZipFile(archive_path) as archive:
            files = {name: archive.read(name) for name in archive.namelist()}
        files["app.js"] += b"\n// changed"
        with ZipFile(archive_path, "w") as archive:
            for name, data in files.items():
                archive.writestr(name, data)
        (self.bundle / "SHA256SUMS").write_text(
            f"{browser.sha256(archive_path.read_bytes())}  browser.zip\n", encoding="ascii")
        with self.assertRaisesRegex(ValueError, "asset checksum"):
            browser.stage_browser_bundle(self.bundle, self.profile)
        self.assertEqual(original, self.files())

    @unittest.skipUnless(PWSH, "PowerShell unavailable; set OBSERVATORY_PWSH")
    def test_powershell_stages_and_replaces_archive_while_game_is_running(self):
        original = self.files()
        preview = self.run_powershell("-WhatIf")
        self.assertEqual(preview.returncode, 0, preview.stderr)
        self.assertEqual(self.files(), original)
        first = self.run_powershell()
        self.assertEqual(first.returncode, 0, first.stderr)
        self.assertEqual(self.destination.read_bytes(), (self.bundle / "browser.zip").read_bytes())
        self.package("0.1.0-alpha.37")
        second = self.run_powershell()
        self.assertEqual(second.returncode, 0, second.stderr)
        self.assertEqual(browser.verify_browser_bundle(self.destination.read_bytes()), "0.1.0-alpha.37")
        self.assertEqual(self.files(without_destination=True), original)
        self.assertEqual(list(self.destination.parent.iterdir()), [self.destination])

    @unittest.skipUnless(PWSH, "PowerShell unavailable; set OBSERVATORY_PWSH")
    def test_powershell_rejects_wrong_profile_and_corrupt_archive(self):
        browser.stage_browser_bundle(self.bundle, self.profile)
        original = self.files()
        metadata = self.profile / "minecraftinstance.json"
        metadata.write_text('{"minecraftVersion":"1.21.2"}', encoding="utf-8")
        wrong_profile = self.run_powershell()
        self.assertNotEqual(wrong_profile.returncode, 0)
        self.assertIn("CurseForge profile is not Minecraft", wrong_profile.stderr)
        metadata.write_bytes(original[metadata.relative_to(self.profile)])
        with (self.bundle / "browser.zip").open("ab") as archive:
            archive.write(b"unexpected")
        corrupt = self.run_powershell()
        self.assertNotEqual(corrupt.returncode, 0)
        self.assertIn("Browser ZIP checksum mismatch", corrupt.stderr)
        self.assertEqual(original, self.files())


if __name__ == "__main__":
    unittest.main()
