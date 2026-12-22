#!/usr/bin/env python3
"""Verify the Linux .deb and Windows MSI installer metadata and run install checks."""
import argparse
import json
import os
from pathlib import Path
import platform
import subprocess
import sys
import tempfile
import time

ROOT = Path(__file__).resolve().parents[1]
UPGRADE_UUID = "a5a940a6-54e6-45e7-b1b0-ee0842d07620"
APP_ID = "org.viptv.app"
DESKTOP_LINES = [
    "Name=VIPTV",
    "Icon=org.viptv.app",
    "Categories=AudioVideo;Video;Player;",
    f"StartupWMClass={APP_ID}",
]


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def verify_desktop_entry(text, executable):
    lines = text.splitlines()
    for expected in DESKTOP_LINES + [f"Exec={executable}"]:
        require(expected in lines, f"The .desktop file is missing {expected}")
    require("Type=Application" in lines, "The .desktop file is missing Type=Application")
    require("Terminal=false" in lines, "The .desktop file is missing Terminal=false")


def verify_deb(package, install, logs_dir, app_image=None, check_window=False):
    package = Path(package).resolve()
    require(package.is_file(), f"No .deb at {package}")
    logs_dir = Path(logs_dir).resolve() if logs_dir else None
    if logs_dir:
        logs_dir.mkdir(parents=True, exist_ok=True)
    report = {"package": str(package), "kind": "deb"}
    with tempfile.TemporaryDirectory(prefix="viptv-deb-verify-") as temporary:
        root = Path(temporary)
        control = root / "control"
        extracted = root / "root"
        subprocess.run(["dpkg-deb", "-e", str(package), str(control)], check=True)
        subprocess.run(["dpkg-deb", "-x", str(package), str(extracted)], check=True)
        control_text = (control / "control").read_text()
        for expected in ("Package: viptv-experiment", "Section: video", "Depends:", "xdg-utils"):
            require(expected in control_text, f"The control file is missing {expected}")
        postinst = (control / "postinst").read_text()
        prerm = (control / "prerm").read_text()
        require("xdg-icon-resource install" in postinst and APP_ID in postinst, "postinst does not register the hicolor icon")
        require("xdg-icon-resource uninstall" in prerm, "prerm does not remove the hicolor icon")
        require("DESKTOP_COMMANDS_INSTALL" not in postinst, "postinst placeholders were not expanded")
        desktop_files = [path for path in extracted.rglob("*.desktop") if path.is_file()]
        require(len(desktop_files) == 1, f"Expected one .desktop file, found {len(desktop_files)}")
        desktop_path = desktop_files[0]
        desktop_text = desktop_path.read_text()
        executable = "/opt/viptv-experiment/bin/VIPTV"
        verify_desktop_entry(desktop_text, executable)
        launcher = extracted / executable.lstrip("/")
        require(launcher.is_file() and os.access(launcher, os.X_OK), "The packaged launcher is missing")
        require((launcher.parents[1] / "lib" / "VIPTV.png").is_file(), "The packaged icon is missing")
        report.update({
            "package_name": "viptv-experiment",
            "section": "video",
            "desktop_file": str(desktop_path.relative_to(extracted)),
            "desktop": desktop_text.splitlines(),
            "launcher": executable,
        })
        if logs_dir:
            (logs_dir / "desktop-entry.txt").write_text(desktop_text)
        if install and platform.system() == "Linux":
            sudo = [] if os.geteuid() == 0 else ["sudo"]
            installed = subprocess.run(sudo + ["dpkg", "-i", str(package)], capture_output=True, text=True)
            if logs_dir:
                (logs_dir / "dpkg-install.log").write_text(installed.stdout + installed.stderr)
            require(installed.returncode == 0, f"dpkg -i failed with {installed.returncode}\n{installed.stdout}\n{installed.stderr}")
            icons = [Path("/usr/share/icons/hicolor/256x256/apps/org.viptv.app.png"),
                     Path("/usr/local/share/icons/hicolor/256x256/apps/org.viptv.app.png")]
            applications = [path for directory in ("/usr/share/applications", "/usr/local/share/applications")
                            for path in Path(directory).glob("*VIPTV*.desktop")]
            icon = next((path for path in icons if path.is_file()), None)
            require(icon is not None, f"The hicolor icon was not installed at {[str(path) for path in icons]}")
            require(applications, "xdg-desktop-menu did not install a desktop entry")
            installed_desktop = applications[0].read_text()
            verify_desktop_entry(installed_desktop, executable)
            report["installed_icon"] = str(icon)
            report["installed_desktop"] = str(applications[0])
            removed = subprocess.run(sudo + ["dpkg", "-r", "viptv-experiment"], capture_output=True, text=True)
            if logs_dir:
                (logs_dir / "dpkg-remove.log").write_text(removed.stdout + removed.stderr)
            require(removed.returncode == 0, f"dpkg -r failed with {removed.returncode}\n{removed.stdout}\n{removed.stderr}")
            require(not any(path.exists() for path in icons), "The hicolor icon remains after uninstall")
            require(not Path("/opt/viptv-experiment/bin/VIPTV").exists(), "The launcher remains after uninstall")
            report["install_uninstall_passed"] = True
    if check_window:
        require(app_image is not None, "--window-class needs --app-image")
        report["window_class"] = verify_window_class(Path(app_image).resolve(), logs_dir)
    return report


def verify_window_class(app_image, logs_dir=None):
    launcher = next((p for p in app_image.rglob("*") if p.is_file() and p.name == "VIPTV" and p.parent.name == "bin"), None)
    require(launcher is not None, f"No VIPTV launcher under {app_image}")
    display = None
    with tempfile.TemporaryDirectory(prefix="viptv-window-") as temporary:
        temp = Path(temporary)
        env = os.environ.copy()
        env.update({
            "HOME": str(temp / "home"),
            "XDG_DATA_HOME": str(temp / "data"),
            "XDG_CONFIG_HOME": str(temp / "config"),
            "XDG_CACHE_HOME": str(temp / "cache"),
        })
        for name in ("home", "data", "config", "cache"):
            (temp / name).mkdir()
        xvfb = None
        app = None
        try:
            xvfb = subprocess.Popen(["Xvfb", "-displayfd", "1", "-screen", "0", "1280x720x24"], stdout=subprocess.PIPE, text=True)
            display = ":" + xvfb.stdout.readline().strip()
            env["DISPLAY"] = display
            app = subprocess.Popen([str(launcher)], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            deadline = time.monotonic() + 45
            classes = []
            while time.monotonic() < deadline:
                tree = subprocess.run(["xwininfo", "-display", display, "-root", "-tree"], capture_output=True, text=True).stdout
                for line in tree.splitlines():
                    parts = line.strip().split()
                    if not parts or not parts[0].startswith("0x"):
                        continue
                    window = parts[0]
                    prop = subprocess.run(["xprop", "-display", display, "-id", window, "WM_CLASS"], capture_output=True, text=True).stdout
                    if "WM_CLASS(STRING)" in prop:
                        classes.append(prop.strip())
                        if APP_ID in prop:
                            result = prop.strip()
                            if logs_dir:
                                (logs_dir / "wm-class.txt").write_text(result + "\n")
                            return result
                time.sleep(0.5)
            raise SystemExit(f"Window class {APP_ID} was not seen; observed: {classes}")
        finally:
            if app is not None and app.poll() is None:
                app.terminate()
                try:
                    app.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    app.kill()
            if xvfb is not None:
                xvfb.terminate()
                try:
                    xvfb.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    xvfb.kill()


MSI_QUERY_SCRIPT = r"""
param([string]$Msi)
$installer = New-Object -ComObject WindowsInstaller.Installer
$db = $installer.OpenDatabase($Msi, 0)
function Emit([string]$name, [string]$sql, [string[]]$fields) {
    Write-Output ("@@TABLE`t" + $name + "`t" + ($fields -join "`t"))
    $view = $db.OpenView($sql)
    $view.Execute()
    while ($true) {
        $record = $view.Fetch()
        if ($null -eq $record) { break }
        $values = @()
        for ($i = 1; $i -le $fields.Count; $i++) { $values += $record.GetString($i) }
        Write-Output ($values -join "`t")
    }
    $view.Close()
}
Emit 'properties' 'SELECT Property, Value FROM Property' @('Property', 'Value')
Emit 'shortcuts' 'SELECT Shortcut, Directory_, Name, Target FROM Shortcut' @('Shortcut', 'Directory_', 'Name', 'Target')
Emit 'directories' 'SELECT Directory, Directory_Parent, DefaultDir FROM Directory' @('Directory', 'Directory_Parent', 'DefaultDir')
try { Emit 'upgrades' 'SELECT UpgradeCode FROM Upgrade' @('UpgradeCode') } catch {}
try { Emit 'shortcutProperties' 'SELECT Shortcut_, Property, Value FROM MsiShortcutProperty' @('Shortcut_', 'Property', 'Value') } catch {}
"""


def run_powershell(script, args=(), cwd=None):
    result = subprocess.run(["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script] + list(args),
                            capture_output=True, text=True, cwd=cwd)
    if result.returncode != 0:
        raise SystemExit(f"PowerShell failed ({result.returncode}): {result.stderr}\n{result.stdout}")
    return result.stdout.strip()


def parse_msi_tables(text):
    tables = {}
    fields = []
    section = None
    for line in text.splitlines():
        if line.startswith("@@TABLE\t"):
            parts = line.split("\t")
            section = parts[1]
            fields = parts[2:]
            tables[section] = []
        elif section is not None and line:
            values = line.split("\t")
            if len(values) < len(fields):
                values += [""] * (len(fields) - len(values))
            tables[section].append(dict(zip(fields, values)))
    tables.setdefault("properties", [])
    tables["properties"] = {row.get("Property"): row.get("Value") for row in tables["properties"]}
    for key in ("shortcuts", "directories", "upgrades", "shortcutProperties"):
        tables.setdefault(key, [])
    return tables


def verify_msi(package, install, logs_dir):
    require(platform.system() == "Windows", "MSI verification must run on Windows")
    package = Path(package).resolve()
    require(package.is_file(), f"No MSI at {package}")
    logs_dir = Path(logs_dir).resolve() if logs_dir else Path(tempfile.mkdtemp(prefix="viptv-msi-verify-"))
    logs_dir.mkdir(parents=True, exist_ok=True)
    query_script = logs_dir / "query-msi.ps1"
    query_script.write_text(MSI_QUERY_SCRIPT)
    output = run_powershell("& '" + str(query_script).replace("'", "''") + "' -Msi '" + str(package).replace("'", "''") + "'")
    tables = parse_msi_tables(output)
    (logs_dir / "msi-tables.txt").write_text(output + "\n")
    (logs_dir / "msi-tables.json").write_text(json.dumps(tables, indent=2) + "\n")
    properties = tables["properties"]
    require(properties.get("ProductName") == "VIPTV", f"ProductName is {properties.get('ProductName')}: {tables}")
    require(any(row.get("UpgradeCode", "").lower() == UPGRADE_UUID for row in tables["upgrades"]),
            f"The Upgrade table does not use {UPGRADE_UUID}: {tables['upgrades']}")
    shortcut_names = [row.get("Name") for row in tables["shortcuts"]]
    require(len(shortcut_names) == 2 and all(name == "VIPTV" for name in shortcut_names),
            f"Expected Start menu and desktop shortcuts named VIPTV: {tables['shortcuts']}")
    aumids = [row for row in tables["shortcutProperties"]
              if row.get("Property") == "System.AppUserModel.ID" and row.get("Value") == APP_ID]
    require(len(aumids) == 2, f"Expected both shortcuts to carry {APP_ID}: {tables['shortcutProperties']}")
    require(properties.get("ALLUSERS") != "1", "The MSI is a per-machine install")
    report = {"package": str(package), "kind": "msi", "tables": tables}
    if install:
        install_log = logs_dir / "msiexec-install.log"
        uninstall_log = logs_dir / "msiexec-uninstall.log"
        installed = subprocess.run(["msiexec.exe", "/i", str(package), "/qn", "/l*v", str(install_log)])
        require(installed.returncode == 0, f"msiexec install failed with {installed.returncode}")
        local = Path(os.environ["LOCALAPPDATA"])
        executable = local / "Programs" / "VIPTV" / "VIPTV.exe"
        program_files = Path(os.environ.get("ProgramFiles", r"C:\Program Files")) / "VIPTV" / "VIPTV.exe"
        require(executable.is_file(), f"Per-user executable missing at {executable}")
        require(not program_files.exists(), f"A per-machine copy was installed at {program_files}")
        shortcuts = [
            Path(os.environ["APPDATA"]) / "Microsoft" / "Windows" / "Start Menu" / "Programs" / "VIPTV" / "VIPTV.lnk",
            Path(os.environ["USERPROFILE"]) / "Desktop" / "VIPTV.lnk",
        ]
        for shortcut in shortcuts:
            require(shortcut.is_file(), f"Shortcut missing at {shortcut}")
        inspect = run_powershell(r"""
param([string]$StartMenu, [string]$Desktop)
$shell = New-Object -ComObject WScript.Shell
$result = @{}
foreach ($path in @($StartMenu, $Desktop)) {
    $link = $shell.CreateShortcut($path)
    $folder = Split-Path $path
    $leaf = Split-Path $path -Leaf
    $app = New-Object -ComObject Shell.Application
    $item = $app.NameSpace($folder).ParseName($leaf)
    $result[$path] = [ordered]@{ target = $link.TargetPath; workingDirectory = $link.WorkingDirectory; appId = $item.ExtendedProperty('System.AppUserModel.ID') }
}
$result | ConvertTo-Json -Depth 4 -Compress
""", [str(shortcuts[0]), str(shortcuts[1])])
        shortcut_info = json.loads(inspect)
        for info in shortcut_info.values():
            require(Path(info["target"]).name.lower() == "viptv.exe", f"Shortcut target is {info['target']}")
            require(info.get("appId") == APP_ID, f"Shortcut AppUserModelID is {info.get('appId')}")
        report.update({
            "installed_executable": str(executable),
            "shortcuts": shortcut_info,
            "install_log": str(install_log),
            "uninstall_log": str(uninstall_log),
        })
        removed = subprocess.run(["msiexec.exe", "/x", str(package), "/qn", "/l*v", str(uninstall_log)])
        require(removed.returncode == 0, f"msiexec uninstall failed with {removed.returncode}")
        require(not executable.exists(), "The executable remains after uninstall")
        for shortcut in shortcuts:
            require(not shortcut.exists(), f"Shortcut remains after uninstall: {shortcut}")
        report["install_uninstall_passed"] = True
        snippets = []
        for log in (install_log, uninstall_log):
            selected = [line.rstrip() for line in log.read_text(errors="replace").splitlines()
                        if any(key in line for key in ("Product:", "Installation success", "Installation completed",
                                                       "Removal completed", "Return value 3", "MainEngineThread is returning"))]
            snippets.extend(selected[-12:])
        (logs_dir / "msiexec-summary.txt").write_text("\n".join(snippets) + "\n")
        report["log_summary"] = snippets
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--deb", type=Path)
    parser.add_argument("--msi", type=Path)
    parser.add_argument("--app-image", type=Path)
    parser.add_argument("--logs-dir", type=Path)
    parser.add_argument("--install", action="store_true")
    parser.add_argument("--window-class", action="store_true")
    parser.add_argument("--json-out", type=Path)
    args = parser.parse_args()
    if args.deb:
        report = verify_deb(args.deb, args.install, args.logs_dir, args.app_image, args.window_class)
    elif args.msi:
        report = verify_msi(args.msi, args.install, args.logs_dir)
    else:
        parser.error("Pass --deb or --msi")
    text = json.dumps(report, indent=2)
    if args.json_out:
        args.json_out.parent.mkdir(parents=True, exist_ok=True)
        args.json_out.write_text(text + "\n")
    print(text)


if __name__ == "__main__":
    main()
