from pathlib import Path
import sys
import tempfile
import shutil
import subprocess
import unittest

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

    def test_desktop_entry_validation_rejects_missing_window_class(self):
        with self.assertRaises(SystemExit):
            verify_desktop_entry("Name=VIPTV\nExec=/opt/viptv-experiment/bin/VIPTV\nType=Application\nTerminal=false\n"
                                 f"Icon={APP_ID}\nCategories=AudioVideo;Video;Player;\n", "/opt/viptv-experiment/bin/VIPTV")


if __name__ == "__main__":
    unittest.main()
