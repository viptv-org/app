from pathlib import Path
import sys
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
from verify_desktop_installers import UPGRADE_UUID, APP_ID, verify_desktop_entry


class DesktopInstallerFilesTest(unittest.TestCase):
    def test_linux_desktop_template_pins_the_window_class_and_category(self):
        template = (ROOT / "packaging/linux/VIPTV.desktop").read_text()
        self.assertIn(f"StartupWMClass={APP_ID}", template.splitlines())
        self.assertIn("Categories=AudioVideo;Video;Player;", template.splitlines())
        self.assertIn(f"Icon={APP_ID}", template.splitlines())
        verify_desktop_entry(template.replace("APPLICATION_NAME", "VIPTV")
                             .replace("APPLICATION_LAUNCHER", "/opt/viptv-experiment/bin/VIPTV"),
                             "/opt/viptv-experiment/bin/VIPTV")

    def test_linux_maintainer_scripts_install_and_remove_the_hicolor_icon(self):
        postinst = (ROOT / "packaging/linux/postinst").read_text()
        prerm = (ROOT / "packaging/linux/prerm").read_text()
        self.assertIn("xdg-icon-resource install --novendor --mode system --context apps --size 256 /opt/viptv-experiment/lib/VIPTV.png org.viptv.app", postinst)
        self.assertIn("xdg-icon-resource uninstall --novendor --mode system --context apps --size 256 org.viptv.app", prerm)
        self.assertIn("DESKTOP_COMMANDS_INSTALL", postinst)
        self.assertIn("DESKTOP_COMMANDS_UNINSTALL", prerm)
        guard = "if [ ! -d /usr/share/desktop-directories ]"
        self.assertLess(postinst.index(guard), postinst.index("DESKTOP_COMMANDS_INSTALL"))

    def test_windows_packaging_is_per_user_with_a_stable_upgrade_uuid(self):
        gradle = (ROOT / "composeApp/build.gradle.kts").read_text()
        for expected in ('packageName = "VIPTV"', "menu = true", 'menuGroup = "VIPTV"', "shortcut = true",
                         "perUserInstall = true", f'upgradeUuid = "{UPGRADE_UUID}"'):
            self.assertIn(expected, gradle)
        wix = (ROOT / "packaging/windows/main.wxs").read_text()
        self.assertIn("ViptvShortcutAumid", wix)
        self.assertIn("InstallFiles", wix)
        self.assertIn("NOT REMOVE", wix)

    def test_linux_launcher_sets_the_same_window_class(self):
        source = (ROOT / "composeApp/src/desktopMain/kotlin/org/viptv/app/DesktopApplicationIdentity.kt").read_text()
        self.assertIn(f'DESKTOP_APP_ID = "{APP_ID}"', source)
        self.assertIn("sun.awt.X11.XToolkit", source)
        self.assertIn("awtAppClassName", source)
        self.assertIn("SetCurrentProcessExplicitAppUserModelID", source)

    def test_desktop_entry_validation_rejects_missing_window_class(self):
        with self.assertRaises(SystemExit):
            verify_desktop_entry("Name=VIPTV\nExec=/opt/viptv-experiment/bin/VIPTV\nType=Application\nTerminal=false\n"
                                 f"Icon={APP_ID}\nCategories=AudioVideo;Video;Player;\n", "/opt/viptv-experiment/bin/VIPTV")


if __name__ == "__main__":
    unittest.main()
