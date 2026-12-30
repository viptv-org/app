#!/usr/bin/env python3
"""Verify the Linux .deb and Windows MSI installer metadata and run install checks."""
import argparse
import json
import os
from pathlib import Path
import platform
import shutil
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
        for expected in ("Package: viptv-experiment", "Section: video", "Depends:"):
            require(expected in control_text, f"The control file is missing {expected}")
        icon = extracted / "usr/share/icons/hicolor/256x256/apps/org.viptv.app.png"
        require(icon.is_file(), "The package does not install the hicolor icon")
        desktop_files = [path for path in extracted.rglob("*.desktop") if path.is_file()]
        require(len(desktop_files) == 1, f"Expected one .desktop file, found {len(desktop_files)}")
        desktop_path = desktop_files[0]
        desktop_text = desktop_path.read_text()
        executable = "/opt/viptv-experiment/bin/VIPTV"
        verify_desktop_entry(desktop_text, executable)
        launcher = extracted / executable.lstrip("/")
        require(launcher.is_file() and os.access(launcher, os.X_OK), "The packaged launcher is missing")
        require((launcher.parents[1] / "lib" / "VIPTV.png").read_bytes() == icon.read_bytes(), "Wrong hicolor icon")
        require(os.access(launcher.with_name("VIPTV-Experiment"), os.X_OK), "The legacy upgrade launcher is missing")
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
            from verify_desktop import verify_native_build
            verify_native_build(Path(executable), Path("/opt/viptv-experiment/lib/app/VIPTV.cfg"), "linux-x64-deb")
            icons = [Path("/usr/share/icons/hicolor/256x256/apps/org.viptv.app.png"),
                     Path("/usr/local/share/icons/hicolor/256x256/apps/org.viptv.app.png")]
            applications = [path for directory in ("/usr/share/applications", "/usr/local/share/applications")
                            for path in Path(directory).glob("*VIPTV*.desktop")]
            icon = next((path for path in icons if path.is_file()), None)
            require(icon is not None, f"The hicolor icon was not installed at {[str(path) for path in icons]}")
            require(applications, "The package did not install a desktop entry")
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




def run_powershell(script, args=(), cwd=None):
    result = subprocess.run(["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script] + list(args),
                            capture_output=True, text=True, cwd=cwd)
    if result.returncode != 0:
        raise SystemExit(f"PowerShell failed ({result.returncode}): {result.stderr}\n{result.stdout}")
    return result.stdout.strip()


def msiinfo_path():
    for name in ("msiinfo", "msiinfo.exe"):
        found = shutil.which(name)
        if found:
            return Path(found)
    prefix = os.environ.get("VIPTV_MPV_PREFIX")
    if prefix:
        candidate = Path(prefix) / "bin" / ("msiinfo.exe" if platform.system() == "Windows" else "msiinfo")
        if candidate.is_file():
            return candidate
    raise SystemExit("msiinfo is required to verify the MSI tables")


def read_msi_table(tool, package, table, fields):
    result = subprocess.run([str(tool), "export", str(package), table], capture_output=True, text=True)
    if result.returncode != 0:
        return []
    lines = result.stdout.splitlines()
    if len(lines) < 3:
        return []
    header = lines[0].split("\t")
    rows = []
    for line in lines[3:]:
        if not line:
            continue
        values = line.split("\t")
        rows.append({field: values[header.index(field)] if field in header and header.index(field) < len(values) else ""
                     for field in fields})
    return rows


def read_msi_table_text(tool, package, table):
    result = subprocess.run([str(tool), "export", str(package), table], capture_output=True, text=True)
    return result.stdout if result.returncode == 0 else ""


def verify_windows_window(executable, logs):
    run_powershell(rf"""
$ErrorActionPreference = 'Stop'
$process = Start-Process '{executable}' -PassThru -RedirectStandardError '{logs / "window.err"}' -RedirectStandardOutput '{logs / "window.log"}'
try {{
    for ($i = 0; $i -lt 45; $i++) {{
        Start-Sleep -Seconds 1
        $process.Refresh()
        if ($process.HasExited) {{ throw "VIPTV exited: $($process.ExitCode)" }}
        if ($i -gt 6 -and $process.MainWindowHandle -ne 0) {{ return }}
    }}
    throw "No main window"
}} finally {{
    if (!$process.HasExited) {{
        $process.CloseMainWindow() | Out-Null
        if (!$process.WaitForExit(6000)) {{ $process.Kill() }}
    }}
}}
""")


def verify_msi(package, install, logs_dir):
    require(platform.system() == "Windows", "MSI verification must run on Windows")
    package = Path(package).resolve()
    require(package.is_file(), f"No MSI at {package}")
    logs_dir = Path(logs_dir).resolve() if logs_dir else Path(tempfile.mkdtemp(prefix="viptv-msi-verify-"))
    logs_dir.mkdir(parents=True, exist_ok=True)
    tool = msiinfo_path()
    tables = {
        "properties": {row["Property"]: row["Value"] for row in read_msi_table(tool, package, "Property", ["Property", "Value"])},
        "shortcuts": read_msi_table(tool, package, "Shortcut", ["Shortcut", "Directory_", "Name", "Target"]),
        "directories": read_msi_table(tool, package, "Directory", ["Directory", "Directory_Parent", "DefaultDir"]),
        "upgrades": read_msi_table(tool, package, "Upgrade", ["UpgradeCode"]),
        "shortcutProperties": read_msi_table(tool, package, "MsiShortcutProperty", ["Shortcut_", "Property", "Value"]),
    }
    (logs_dir / "msi-tables.json").write_text(json.dumps(tables, indent=2) + "\n")
    properties = tables["properties"]
    require(properties.get("ProductName") == "VIPTV", f"ProductName is {properties.get('ProductName')}: {tables}")
    require(any(row.get("UpgradeCode", "").strip("{}").lower() == UPGRADE_UUID for row in tables["upgrades"]),
            f"The Upgrade table does not use {UPGRADE_UUID}: {tables['upgrades']}")
    shortcut_names = [row.get("Name") for row in tables["shortcuts"]]
    require(len(shortcut_names) == 2 and all(name == "VIPTV" for name in shortcut_names),
            f"Expected Start menu and desktop shortcuts named VIPTV: {tables['shortcuts']}")
    shortcut_properties = read_msi_table_text(tool, package, "MsiShortcutProperty")
    (logs_dir / "msi-shortcut-properties.txt").write_text(shortcut_properties + "\n")
    aumids = [line for line in shortcut_properties.splitlines()
              if "System.AppUserModel.ID" in line and APP_ID in line]
    require(len(aumids) == 2, f"Expected both shortcuts to carry {APP_ID}: {shortcut_properties}")
    require(properties.get("ALLUSERS") != "1", "The MSI is a per-machine install")
    report = {"package": str(package), "kind": "msi", "tables": tables}
    if install:
        install_log = logs_dir / "msiexec-install.log"
        uninstall_log = logs_dir / "msiexec-uninstall.log"
        installed = subprocess.run(["msiexec.exe", "/i", str(package), "/qn", "/l*v", str(install_log)])
        require(installed.returncode == 0, f"msiexec install failed with {installed.returncode}")
        local = Path(os.environ["LOCALAPPDATA"])
        executable = local / "VIPTV" / "VIPTV.exe"
        program_files = Path(os.environ.get("ProgramFiles", r"C:\Program Files")) / "VIPTV" / "VIPTV.exe"
        require(executable.is_file(), f"Per-user executable missing at {executable}")
        require(not program_files.exists(), f"A per-machine copy was installed at {program_files}")
        from verify_desktop import verify_native_build
        build = verify_native_build(executable, executable.parent / "app/VIPTV.cfg", "windows-x64")
        require(properties.get("ProductVersion") == build["viptv.version.name"].split("+")[0],
                "The Windows Installer version differs from the executable")
        require(not (executable.parent / "runtime").is_dir(), "A JVM distribution survived the upgrade")
        require(not any(executable.parent.rglob("*.jar")), "A JVM application survived the upgrade")
        verify_windows_window(executable, logs_dir)
        shortcuts = [
            Path(os.environ["APPDATA"]) / "Microsoft" / "Windows" / "Start Menu" / "Programs" / "VIPTV" / "VIPTV.lnk",
            Path(os.environ["USERPROFILE"]) / "Desktop" / "VIPTV.lnk",
        ]
        for shortcut in shortcuts:
            require(shortcut.is_file(), f"Shortcut missing at {shortcut}")
        def ps_quote(value):
            return "'" + value.replace("'", "''") + "'"

        inspect = run_powershell(rf"""
$startMenu = {ps_quote(str(shortcuts[0]))}
$desktop = {ps_quote(str(shortcuts[1]))}
$shell = New-Object -ComObject WScript.Shell
$result = @{{}}
foreach ($path in @($startMenu, $desktop)) {{
    $link = $shell.CreateShortcut($path)
    $folder = Split-Path $path
    $leaf = Split-Path $path -Leaf
    $app = New-Object -ComObject Shell.Application
    $item = $app.NameSpace($folder).ParseName($leaf)
    $result[$path] = [ordered]@{{ target = $link.TargetPath; workingDirectory = $link.WorkingDirectory; appId = $item.ExtendedProperty('System.AppUserModel.ID') }}
}}
$result | ConvertTo-Json -Depth 4 -Compress
""")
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
