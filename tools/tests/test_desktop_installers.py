from pathlib import Path
import os
import sys
import tempfile
import shutil
import subprocess
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
from verify_desktop_installers import APP_ID, verify_desktop_entry


class DesktopInstallerFilesTest(unittest.TestCase):
    @unittest.skipUnless(shutil.which('dpkg-deb'), 'needs dpkg-deb')
    def test_deb_contains_the_native_launcher_menu_and_legacy_upgrade_path(self):
        from package_linux import build_deb
        from verify_desktop_installers import verify_deb
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            image = root / "app"
            (image / "bin").mkdir(parents=True)
            (image / "lib/app").mkdir(parents=True)
            (image / "lib/app/VIPTV.cfg").write_text("java-options=-Dviptv.version.code=6421\n")
            shutil.copy2(ROOT / "packaging/linux/legacy-launcher.sh", image / "bin/VIPTV-Experiment")
            shutil.copy2(ROOT / "composeApp/src/desktopMain/resources/viptv-app-icon-256.png", image / "lib/VIPTV.png")
            launcher = image / "bin/VIPTV"
            launcher.write_text("#!/bin/sh\necho VIPTV\n")
            launcher.chmod(0o755)
            deb = root / "app.deb"
            build_deb(image, deb, ["libc.so.6"])
            self.assertEqual("viptv-experiment", verify_deb(deb, False, None)["package_name"])
            self.assertEqual("0.1.5421", subprocess.check_output(["dpkg-deb", "-f", deb, "Version"], text=True).strip())
            subprocess.run(["dpkg-deb", "-x", deb, root / "extracted"], check=True)
            legacy = root / "extracted/opt/viptv-experiment/bin/VIPTV-Experiment"
            self.assertEqual("VIPTV", subprocess.check_output([legacy], text=True).strip())

    def test_upgrade_check_requires_two_package_files_before_contacting_docker(self):
        with tempfile.TemporaryDirectory() as temporary:
            existing = Path(temporary) / "native.deb"
            existing.touch()
            missing = Path(temporary) / "old.deb"
            for current, previous in [(existing, missing), (missing, existing), (existing, temporary)]:
                with self.subTest(current=current, previous=previous):
                    result = subprocess.run([sys.executable, ROOT / "tools/verify_linux_deb.py",
                                             "--deb", current, "--previous-deb", previous],
                                            env={**os.environ, "PATH": temporary}, capture_output=True, text=True)
                    self.assertEqual(2, result.returncode, result.stderr)
                    self.assertIn("is not a package file", result.stderr)

    def test_windows_packaging_rejects_an_empty_payload(self):
        from package_desktop_installer import per_user_payload
        with tempfile.TemporaryDirectory() as temporary:
            source = Path(temporary) / "payload.wxs"
            source.write_text('<Wix xmlns="http://schemas.microsoft.com/wix/2006/wi"/>')
            with self.assertRaisesRegex(ValueError, "no native payload"):
                per_user_payload(source)

    def test_per_user_msi_owns_its_files_in_hkcu_and_removes_empty_directories(self):
        from package_desktop_installer import per_user_payload
        with tempfile.TemporaryDirectory() as temporary:
            source = Path(temporary) / "payload.wxs"
            source.write_text("""<Wix xmlns="http://schemas.microsoft.com/wix/2006/wi">
                <Fragment><DirectoryRef Id="INSTALLDIR"><Directory Id="Lib" Name="bin"/></DirectoryRef></Fragment>
                <Fragment><ComponentGroup Id="NativePayload">
                    <Component Id="App" Directory="INSTALLDIR"><File Source="VIPTV.exe" KeyPath="yes"/></Component>
                    <Component Id="Jawt" Directory="Lib"><File Source="bin/jawt.dll" KeyPath="yes"/></Component>
                </ComponentGroup></Fragment></Wix>""")
            per_user_payload(source)
            result = ET.parse(source)
            keys = result.findall(".//{*}RegistryValue[@Root='HKCU'][@KeyPath='yes']")
            self.assertEqual(2, len({key.get('Name') for key in keys}))
            self.assertFalse(result.findall(".//{*}File[@KeyPath='yes']"))
            folders = result.findall(".//{*}RemoveFolder[@On='uninstall']")
            self.assertEqual({'INSTALLDIR', 'Lib'}, {folder.get('Directory') for folder in folders})
            self.assertEqual({'VIPTV.exe', 'bin/jawt.dll'}, {file.get('Source') for file in result.findall(".//{*}File")})

    def test_desktop_entry_validation_rejects_missing_window_class(self):
        with self.assertRaises(SystemExit):
            verify_desktop_entry("Name=VIPTV\nExec=/opt/viptv-experiment/bin/VIPTV\nType=Application\nTerminal=false\n"
                                 f"Icon={APP_ID}\nCategories=AudioVideo;Video;Player;\n", "/opt/viptv-experiment/bin/VIPTV")


if __name__ == "__main__":
    unittest.main()
