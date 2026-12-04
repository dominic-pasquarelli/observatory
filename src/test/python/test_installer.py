"""Exercise installer transactions with PowerShell, without starting Minecraft.

Set OBSERVATORY_PWSH to an official pwsh binary when it is not on PATH.
Win32 process discovery is mocked; these tests do not establish Windows/CurseForge compatibility.
"""
import importlib.util
import json
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[3]
PWSH = os.environ.get("OBSERVATORY_PWSH") or shutil.which("pwsh")
spec = importlib.util.spec_from_file_location("fixture", Path(__file__).with_name("test_package_build.py"))
fixture = importlib.util.module_from_spec(spec)
spec.loader.exec_module(fixture)


def ps_literal(value):
    return "'" + str(value).replace("'", "''") + "'"


@unittest.skipUnless(PWSH, "PowerShell unavailable; set OBSERVATORY_PWSH")
class InstallerTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.profile = self.root / "test profile"
        self.mods = self.profile / "mods"
        self.mods.mkdir(parents=True)
        self.foreign = self.mods / "other-mod.jar"
        self.foreign.write_bytes(b"Unrelated file stays byte-identical")
        self.jar = self.make_jar(self.root / "observatory-new.jar")
        self.bundle = self.root / "bundle"
        fixture.package_build.package(self.jar, self.bundle, "a" * 40)
        self.install_jar = self.bundle / self.jar.name

    @staticmethod
    def make_jar(path, version="0.1.0-alpha.1"):
        with ZipFile(path, "w") as archive:
            archive.writestr("META-INF/neoforge.mods.toml", fixture.TOML.replace("0.1.0-alpha.1", version))
            archive.writestr("META-INF/MANIFEST.MF", fixture.MANIFEST.replace("0.1.0-alpha.1", version))
        return path

    def run_installer(self, extra="", setup=""):
        code = "$ErrorActionPreference = 'Stop'\nfunction global:Get-CimInstance { param($ClassName, $Filter) @() }\n"
        code += setup + "\n& " + ps_literal(ROOT / "scripts" / "Install-Observatory.ps1")
        code += " -JarPath " + ps_literal(self.install_jar) + " -ProfilePath " + ps_literal(self.profile) + " " + extra
        return subprocess.run([PWSH, "-NoLogo", "-NoProfile", "-NonInteractive", "-Command", code],
                              capture_output=True, text=True, timeout=30)

    def snapshot(self):
        return {p.relative_to(self.profile).as_posix(): p.read_bytes()
                for p in self.profile.rglob("*") if p.is_file()}

    def test_replaces_own_renamed_jar_and_preserves_foreign_mod(self):
        old = self.make_jar(self.mods / "my-previous-renamed-file.jar", "0.0.9")
        previous = old.read_bytes()
        result = self.run_installer()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertFalse(old.exists())
        self.assertEqual((self.mods / self.jar.name).read_bytes(), self.jar.read_bytes())
        self.assertEqual(self.foreign.read_bytes(), b"Unrelated file stays byte-identical")
        backups = list((self.profile / "observatory-backups").rglob(old.name))
        self.assertEqual(len(backups), 1)
        self.assertEqual(backups[0].read_bytes(), previous)

    def test_what_if_writes_nothing(self):
        before = self.snapshot()
        result = self.run_installer("-WhatIf")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.snapshot(), before)
        self.assertFalse((self.profile / "observatory-backups").exists())

    def test_installing_identical_jar_keeps_current_copy(self):
        installed = self.mods / "current-renamed.jar"
        shutil.copyfile(self.install_jar, installed)
        before = self.snapshot()
        result = self.run_installer()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.snapshot(), before)
        self.assertFalse((self.profile / "observatory-backups").exists())

    def test_profile_launcher_only_saves_confirmed_curseforge_target(self):
        updater = self.root / "extracted updater"
        with ZipFile(self.bundle / "Observatory-Updater.zip") as archive:
            archive.extractall(updater)
        launcher = updater / "Update-Observatory-Profile.ps1"
        arguments = [PWSH, "-NoLogo", "-NoProfile", "-NonInteractive", "-File", str(launcher),
                     "-ProfilePath", str(self.profile), "-ConfigureOnly"]
        config = updater / "observatory-profile.json"
        wrong = subprocess.run(arguments, capture_output=True, text=True, timeout=30)
        self.assertNotEqual(wrong.returncode, 0)
        self.assertFalse(config.exists())

        instance = {"minecraftVersion": "1.21.1", "baseModLoader": {"name": "neoforge-21.1.265"}}
        (self.profile / "minecraftinstance.json").write_text(json.dumps(instance))
        accepted = subprocess.run(arguments, capture_output=True, text=True, timeout=30)
        self.assertEqual(accepted.returncode, 0, accepted.stderr)
        saved = json.loads(config.read_text(encoding="utf-8-sig"))
        self.assertEqual(saved, {"schemaVersion": 1, "profilePath": str(self.profile.resolve())})

        repository = "dominic-pasquarelli/observatory"
        run = {"status": "completed", "conclusion": "success", "headBranch": "main", "headSha": "a" * 40,
               "event": "push", "workflowName": "Build Observatory", "url": "https://github.com/workflow/run"}
        details = {"id": 41, "path": ".github/workflows/build.yml", "head_sha": run["headSha"],
                   "head_repository": {"full_name": repository}}
        code = f"""$ErrorActionPreference = 'Stop'
            function global:Get-CimInstance {{ param($ClassName, $Filter) @() }}
            function global:gh {{
                $global:LASTEXITCODE = 0
                if ($args[0] -eq 'api') {{ return {ps_literal(json.dumps(details))} }}
                if ($args[1] -eq 'list') {{ return '[{{"databaseId": 41}}]' }}
                if ($args[1] -eq 'view') {{ return {ps_literal(json.dumps(run))} }}
                if ($args[1] -eq 'download') {{
                    Copy-Item -Path (Join-Path {ps_literal(self.bundle)} '*') -Destination $args[-1]
                    return
                }}
                throw 'Unexpected GitHub CLI call'
            }}
            & {ps_literal(launcher)}
        """
        applied = subprocess.run([PWSH, "-NoLogo", "-NoProfile", "-NonInteractive", "-Command", code],
                                 capture_output=True, text=True, timeout=30)
        self.assertEqual(applied.returncode, 0, applied.stderr)
        self.assertEqual((self.mods / self.jar.name).read_bytes(), self.jar.read_bytes())

    def test_offline_bundle_prompts_and_installs_only_in_matching_curseforge_profile(self):
        installer = self.root / "extracted installer"
        with ZipFile(self.bundle / fixture.package_build.INSTALLER_ZIP) as archive:
            archive.extractall(installer)
        launcher = installer / "Install-Observatory-Bundle.ps1"
        instance_path = self.profile / "minecraftinstance.json"
        code = f"""$ErrorActionPreference = 'Stop'
            function global:Get-CimInstance {{ param($ClassName, $Filter) @() }}
            function global:gh {{ throw 'The local bundle must not need GitHub' }}
            function global:Read-Host {{ return {ps_literal('"' + str(self.profile.resolve()) + '"')} }}
            & {ps_literal(launcher)}
        """

        def run(options=""):
            return subprocess.run([PWSH, "-NoLogo", "-NoProfile", "-NonInteractive", "-Command",
                                   code.rstrip() + " " + options], capture_output=True, text=True, timeout=30)

        rejected = run()
        self.assertNotEqual(rejected.returncode, 0)
        self.assertIn("CurseForge profile folder with instance metadata", rejected.stderr)
        self.assertFalse((self.mods / self.jar.name).exists())

        instance_path.write_text(json.dumps({"minecraftVersion": "1.21.1",
                                            "baseModLoader": {"name": "neoforge-21.1.265"}}))
        before = self.snapshot()
        preview = run("-WhatIf")
        self.assertEqual(preview.returncode, 0, preview.stderr)
        self.assertIn("What if:", preview.stdout)
        self.assertEqual(self.snapshot(), before)

        installed = run()
        self.assertEqual(installed.returncode, 0, installed.stderr)
        self.assertEqual((self.mods / self.jar.name).read_bytes(), self.jar.read_bytes())
        self.assertEqual(self.foreign.read_bytes(), before["mods/other-mod.jar"])

    def test_bad_checksum_fails_before_mod_changes(self):
        before = self.snapshot()
        self.install_jar.write_bytes(self.install_jar.read_bytes() + b"modified")
        result = self.run_installer()
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.snapshot(), before)
        self.assertFalse((self.profile / "observatory-backups").exists())

    def test_wrong_profile_version_fails_without_mod_changes(self):
        (self.profile / "minecraftinstance.json").write_text(json.dumps({"minecraftVersion": "1.21.2"}))
        before = self.snapshot()
        result = self.run_installer()
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.snapshot(), before)

    def test_curseforge_version_aliases_are_accepted(self):
        loader = {"name": "neoforge-21.1.265"}
        instances = (
            {"gameVersion": "1.21.1", "baseModLoader": loader},
            {"baseModLoader": {**loader, "minecraftVersion": "1.21.1"}},
            {"minecraftVersion": "1.21.1", "gameVersion": "1.21.1",
             "baseModLoader": {**loader, "minecraftVersion": "1.21.1"}},
        )
        for instance in instances:
            with self.subTest(instance=instance):
                (self.profile / "minecraftinstance.json").write_text(json.dumps(instance))
                before = self.snapshot()
                result = self.run_installer("-RequireCurseForge -WhatIf")
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertIn("What if:", result.stdout)
                self.assertEqual(self.snapshot(), before)

    def test_conflicting_curseforge_versions_fail_before_mod_changes(self):
        instance = {"gameVersion": "1.21.1",
                    "baseModLoader": {"name": "neoforge-21.1.265", "minecraftVersion": "1.21.2"}}
        (self.profile / "minecraftinstance.json").write_text(json.dumps(instance))
        before = self.snapshot()
        result = self.run_installer("-RequireCurseForge")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("conflicting Minecraft versions", result.stderr)
        self.assertEqual(self.snapshot(), before)

    def test_unknown_destination_is_not_overwritten(self):
        (self.mods / self.jar.name).write_bytes(b"An unrelated artifact using that filename")
        before = self.snapshot()
        result = self.run_installer()
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.snapshot(), before)

    def test_running_minecraft_blocks_installation(self):
        before = self.snapshot()
        result = self.run_installer(setup="function global:Get-CimInstance { param($ClassName, $Filter) [pscustomobject]@{CommandLine='net.minecraft.client.main.Main'} }")
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.snapshot(), before)

    def test_failed_install_restores_previous_jar(self):
        old = self.make_jar(self.mods / "previous.jar", "0.0.9")
        previous = old.read_bytes()
        setup = """function global:Move-Item {
            param($LiteralPath, $Destination)
            if ($LiteralPath.EndsWith('.tmp')) { throw 'Simulated installation failure' }
            Microsoft.PowerShell.Management\\Move-Item -LiteralPath $LiteralPath -Destination $Destination
        }"""
        result = self.run_installer(setup=setup)
        self.assertNotEqual(result.returncode, 0)
        self.assertTrue(old.exists(), result.stderr)
        self.assertEqual(old.read_bytes(), previous)
        self.assertFalse((self.mods / self.jar.name).exists())
        self.assertEqual(self.foreign.read_bytes(), b"Unrelated file stays byte-identical")


if __name__ == "__main__":
    unittest.main()
