"""Distribution invariants tested without launching Minecraft."""
import importlib.util
import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from zipfile import ZipFile

SCRIPT = Path(__file__).resolve().parents[3] / "scripts" / "package_build.py"
spec = importlib.util.spec_from_file_location("package_build", SCRIPT)
package_build = importlib.util.module_from_spec(spec)
with patch.object(sys, "path", [str(SCRIPT.parent), *sys.path]):
    spec.loader.exec_module(package_build)

import observatory_map_bundle

TOML = '''modLoader="javafml"
[[mods]]
modId="observatory_debug"
version="0.1.0-alpha.1"
[[dependencies.observatory_debug]]
modId="minecraft"
type="required"
versionRange="[1.21.1]"
side="BOTH"
[[dependencies.observatory_debug]]
modId="neoforge"
type="required"
versionRange="[21.1.265,21.2)"
side="BOTH"
'''
MANIFEST = '''Manifest-Version: 1.0
Implementation-Title: Observatory
Implementation-Version: 0.1.0-alpha.1
Observatory-Minecraft: 1.21.1
Observatory-Loader: neoforge
Observatory-NeoForge: 21.1.265
'''


class PackageTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)

    def fixture(self, toml=TOML, manifest=MANIFEST, extra=None):
        jar = self.root / "observatory-test.jar"
        with ZipFile(jar, "w") as archive:
            archive.writestr("META-INF/neoforge.mods.toml", toml)
            archive.writestr("META-INF/MANIFEST.MF", manifest)
            archive.writestr("dev/observatory/Observatory.class", b"test")
            if extra:
                archive.writestr(extra, b"unexpected")
        return jar

    def test_bundle_hashes_actual_bytes_and_metadata(self):
        jar = self.fixture()
        output = self.root / "bundle"
        result = package_build.package(jar, output, "a" * 40)
        self.assertEqual(result["sha256"], package_build.digest(jar))
        self.assertEqual(json.loads((output / "build-metadata.json").read_text()), result)
        for line in (output / "SHA256SUMS").read_text().splitlines():
            checksum, name = line.split("  ")
            self.assertEqual(checksum, package_build.digest(output / name))

    def test_bundle_includes_complete_windows_updater(self):
        output = self.root / "bundle"
        package_build.package(self.fixture(), output)
        with ZipFile(output / "Observatory-Updater.zip") as updater:
            self.assertCountEqual(updater.namelist(), package_build.UPDATER_FILES)
            command = updater.read("Update-Observatory.cmd")
            self.assertIn(b"Update-Observatory-Profile.ps1", command)
            self.assertIn(b"\r\n", command)

    def test_windows_install_includes_verified_jar_and_local_launcher(self):
        jar = self.fixture()
        output = self.root / "bundle"
        package_build.package(jar, output)
        with ZipFile(output / package_build.INSTALLER_ZIP) as installer:
            self.assertCountEqual(installer.namelist(),
                                  (*package_build.INSTALLER_FILES, jar.name, "build-metadata.json", "SHA256SUMS"))
            self.assertEqual(installer.read(jar.name), jar.read_bytes())
            self.assertEqual(installer.read("build-metadata.json"), (output / "build-metadata.json").read_bytes())
            for line in installer.read("SHA256SUMS").decode("ascii").splitlines():
                checksum, name = line.split("  ")
                self.assertEqual(checksum, package_build.digest(output / name))
            self.assertIn(b'Install-Observatory-Bundle.ps1" -Confirm\r\n', installer.read("Install-Observatory.cmd"))

    def test_browser_bundle_is_reproducible_and_contains_only_versioned_web_assets(self):
        jar = self.fixture(manifest=MANIFEST + "Observatory-Web-API: 1\n")
        assets = {name: name.encode("utf-8") for name in observatory_map_bundle.BROWSER_ASSETS}
        with ZipFile(jar, "a") as archive:
            for name, data in assets.items():
                archive.writestr("observatory-map/" + name, data)
        first = self.root / "first"
        second = self.root / "second"
        metadata = package_build.package(jar, first)
        package_build.package(jar, second)
        self.assertEqual(metadata["browserApiVersion"], 1)
        filename = f"Observatory-{metadata['modVersion']}-Map-Update.zip"
        self.assertEqual((first / filename).read_bytes(), (second / filename).read_bytes())
        with ZipFile(first / filename) as update:
            self.assertCountEqual(update.namelist(), (*package_build.MAP_UPDATE_FILES, "browser.zip", "SHA256SUMS"))
            payload = update.read("browser.zip")
            self.assertEqual(observatory_map_bundle.verify_browser_bundle(payload), metadata["modVersion"])
            self.assertEqual(update.read("SHA256SUMS").decode("ascii"),
                             f"{observatory_map_bundle.sha256(payload)}  browser.zip\n")
        self.assertIn(f"{package_build.digest(first / filename)}  {filename}", (first / "SHA256SUMS").read_text())

    def test_loader_build_requires_supported_browser_api_and_complete_assets(self):
        output = self.root / "bundle"
        with self.assertRaisesRegex(ValueError, "browser assets"):
            package_build.package(self.fixture(manifest=MANIFEST + "Observatory-Web-API: 1\n"), output)
        with self.assertRaisesRegex(ValueError, "Unsupported browser API"):
            package_build.package(self.fixture(manifest=MANIFEST + "Observatory-Web-API: 2\n"), output)
        self.assertFalse(output.exists())

    def test_rejects_additional_runtime_mod(self):
        jar = self.fixture(toml=TOML + '''\n[[dependencies.observatory_debug]]
modId="create"
type="required"
side="BOTH"
''')
        with self.assertRaisesRegex(ValueError, "runtime dependencies"):
            package_build.verify_jar(jar)

    def test_rejects_bundled_platform_code_and_jars(self):
        for extra in ("net/minecraft/Some.class", "META-INF/jarjar/library.jar", "com/example/Library.class"):
            with self.subTest(extra=extra):
                with self.assertRaisesRegex(ValueError, "Bundled"):
                    package_build.verify_jar(self.fixture(extra=extra))

    def test_rejects_mismatched_version(self):
        with self.assertRaisesRegex(ValueError, "disagree"):
            package_build.verify_jar(self.fixture(manifest=MANIFEST.replace("1.21.1", "1.21.2")))

    def test_rejects_wrong_mod_or_game(self):
        for replacement in (TOML.replace('modId="observatory_debug"', 'modId="someone_else"'),
                            TOML.replace("[1.21.1]", "[1.21,1.22)")):
            with self.subTest(toml=replacement):
                with self.assertRaises(ValueError):
                    package_build.verify_jar(self.fixture(toml=replacement))

    def test_rejects_path_traversal(self):
        with self.assertRaisesRegex(ValueError, "Unsafe"):
            package_build.verify_jar(self.fixture(extra="../outside.class"))


if __name__ == "__main__":
    unittest.main()
