"""Bundle a native libmpv runtime; hash every byte before it enters JVM resources.

Use VIPTV_MPV_RUNTIME_DIR for an audited, preassembled runtime (manifest.json plus
flat native files). macOS builds the runtime and its dependency closure from the
sources pinned in tools/build_mpv_macos.py; Linux assembles from the installed
development library; Windows requires a flat runtime including its dependent DLLs.
Builds record exact hashes and host ABI; qualification applies only to that host.
"""
from pathlib import Path
import argparse, hashlib, json, os, platform, re, shutil, subprocess, tempfile

import desktop_native_cache
from macos_signing import sign_like_packaging

ROOT = Path(__file__).resolve().parents[1]

def sha(path):
    checksum = hashlib.sha256()
    with path.open('rb') as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b''):
            checksum.update(chunk)
    return checksum.hexdigest()


def resolve_linux_library():
    import ctypes.util
    soname = ctypes.util.find_library('mpv')
    assert soname, 'Install libmpv development/runtime packages, or set VIPTV_MPV_RUNTIME_DIR'
    ldconfig = shutil.which('ldconfig') or shutil.which('ldconfig', path='/usr/sbin:/sbin')
    if not ldconfig:
        raise SystemExit('ldconfig is required to locate libmpv')
    cache = subprocess.check_output([ldconfig, '-p'], text=True)
    match = re.search(r'\s' + re.escape(soname) + r'\s.*=>\s+(\S+)', cache)
    library = Path(match.group(1)) if match else Path('/usr/lib') / soname
    assert library.is_file()
    return library


def fingerprint(runtime):
    system = platform.system()
    arch = 'aarch64' if platform.machine().lower() in ('arm64', 'aarch64') else 'x86-64'
    scripts = {
        name: sha(ROOT / name)
        for name in ('tools/build_mpv.py', 'tools/build_mpv_macos.py', 'tools/macos-deployment-target.txt',
                     'tools/macos_signing.py', 'tools/desktop_native_cache.py')
    }
    notices = {
        path.relative_to(ROOT).as_posix(): sha(path)
        for path in sorted((ROOT / 'native/mpv').rglob('*'))
        if path.is_file()
    }
    host_info = {}
    if runtime:
        source = Path(runtime).resolve()
        host_info['runtime_manifest'] = sha(source / 'manifest.json')
    elif system == 'Linux':
        library = resolve_linux_library().resolve()
        stat = library.stat()
        host_info['library'] = [str(library), stat.st_size, stat.st_mtime_ns]
        host_info['mpv_version'] = subprocess.check_output(['mpv', '--version'], text=True, encoding='utf-8', errors='replace')
    elif system == 'Darwin':
        import build_mpv_macos
        host_info['runtime_build'] = build_mpv_macos.fingerprint()
        host_info['target'] = build_mpv_macos.floor()
    elif system == 'Windows':
        prefix = Path(os.getenv('VIPTV_MPV_PREFIX', 'C:/msys64/ucrt64'))
        binary = prefix / 'bin'
        library = (binary / 'libmpv-2.dll').resolve()
        assert library.is_file(), 'Install MSYS2 UCRT64 mpv or set VIPTV_MPV_RUNTIME_DIR'
        stat = library.stat()
        host_info['library'] = [str(library), stat.st_size, stat.st_mtime_ns]
        host_info['mpv_version'] = subprocess.check_output([str(binary / 'mpv.exe'), '--version'], text=True, encoding='utf-8', errors='replace')
    else:
        raise SystemExit('Unsupported desktop platform')
    return desktop_native_cache.compute_key(
        'desktop-mpv',
        {'system': system, 'arch': arch, 'scripts': scripts, 'notices': notices, 'host': host_info},
    )


def record_windows_components(prefix, files, stage):
    root = prefix.parent
    pacman = None
    for candidate in (root / "usr/bin/pacman.exe", root / "usr/bin/pacman", shutil.which("pacman")):
        if candidate and Path(candidate).is_file():
            pacman = str(candidate)
            break
    if not pacman:
        raise SystemExit("MSYS2 pacman is required to record Windows runtime licence metadata")
    prefix_posix = "/" + prefix.name
    packages = {}
    package_files = {}

    def package_listing(package):
        if package not in package_files:
            listing = subprocess.run([pacman, "-Ql", package], capture_output=True, text=True, encoding="utf-8", errors="replace")
            package_files[package] = [
                line.split(" ", 1)[1].strip() for line in listing.stdout.splitlines() if " " in line
            ] if listing.returncode == 0 else []
        return package_files[package]

    for file in files.values():
        owner = None
        for path in (prefix_posix + "/bin/" + file.name, str(file)):
            result = subprocess.run([pacman, "-Qqo", path], capture_output=True, text=True, encoding="utf-8", errors="replace")
            if result.returncode == 0 and result.stdout.strip():
                owner = result.stdout.strip().splitlines()[0]
                break
        if owner:
            packages.setdefault(owner, set()).add(file.name)
    if not packages:
        wanted = {file.name.lower() for file in files.values()}
        installed = subprocess.run([pacman, "-Qq"], capture_output=True, text=True, encoding="utf-8", errors="replace")
        for package in installed.stdout.splitlines():
            package = package.strip()
            if not package:
                continue
            if any(Path(path).name.lower() in wanted for path in package_listing(package)):
                packages.setdefault(package, set())
    components = []
    for package in sorted(packages):
        info_result = subprocess.run([pacman, "-Qi", package], capture_output=True, text=True, encoding="utf-8", errors="replace")
        if info_result.returncode != 0:
            continue
        fields = {}
        for line in info_result.stdout.splitlines():
            if ":" in line and not line.startswith(" "):
                key, value = line.split(":", 1)
                fields[key.strip()] = value.strip()
        copied = []
        for path in package_listing(package):
            base = path.rsplit("/", 1)[-1]
            lowered = base.lower()
            in_license_dir = "/licenses/" in path.lower() or "/license/" in path.lower()
            if not (in_license_dir or lowered.startswith(("license", "licence", "copying", "notice"))):
                continue
            source = root / path.lstrip("/")
            if not source.is_file() or source.stat().st_size > 600_000:
                continue
            safe_base = "".join(char if char.isalnum() or char in "._-" else "_" for char in base)
            target_name = f"package-{package}-{len(copied)}-{safe_base}"
            shutil.copy2(source, stage / target_name)
            copied.append(target_name)
        licence = ", ".join(part.strip() for part in fields.get("Licenses", "").split(None) if part.strip()) or fields.get("Licenses", "")
        label = package
        if label.startswith("mingw-w64-ucrt-x86_64-"):
            label = label[len("mingw-w64-ucrt-x86_64-"):]
        components.append({
            "name": package,
            "label": label,
            "version": fields.get("Version", ""),
            "licence": fields.get("Licenses", "").strip(),
            "source": fields.get("URL", "").strip(),
            "license_files": copied,
        })
    return components


def build():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--runtime', type=Path, default=os.getenv('VIPTV_MPV_RUNTIME_DIR'))
    parser.add_argument('--fingerprint', action='store_true')
    args = parser.parse_args()
    if args.fingerprint:
        try:
            print(fingerprint(args.runtime))
        except (AssertionError, OSError, subprocess.CalledProcessError, SystemExit):
            raise SystemExit(1)
        return
    key = fingerprint(args.runtime)
    system = platform.system()
    name = {'Linux': 'linux', 'Darwin': 'darwin', 'Windows': 'win32'}[system]
    arch = 'aarch64' if platform.machine().lower() in ('arm64', 'aarch64') else 'x86-64'
    target = ROOT / 'composeApp/build/mpvResources/mpv-runtime' / (name + '-' + arch)
    if desktop_native_cache.restore('desktop-mpv', key, target):
        try:
            manifest = json.loads((target / 'manifest.json').read_text())
            if manifest.get('platform') == name + '-' + arch and (target / manifest['library']).is_file():
                print(f'desktop-mpv: validated native cache hit ({key[:12]})', flush=True)
                return
        except (OSError, ValueError, KeyError):
            pass
    target.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='.mpv-', dir=target.parent) as temporary:
        stage = Path(temporary) / 'runtime'
        stage.mkdir()
        if args.runtime:
            source = Path(args.runtime).resolve()
            manifest = json.loads((source / 'manifest.json').read_text())
            assert manifest['platform'] == name + '-' + arch
            assert manifest['abi_major'] == 2
            assert manifest['library'] in manifest['files']
            for filename, digest in manifest['files'].items():
                assert Path(filename).name == filename and filename not in ('.', '..')
                file = source / filename
                assert sha(file) == digest, f'Native mpv checksum mismatch: {filename}'
                shutil.copy2(file, stage / filename)
        elif system == 'Linux':
            library = resolve_linux_library()
            listing = subprocess.check_output(['ldd', str(library)], text=True)
            assert 'not found' not in listing
            # The host supplies libc and its graphics/driver dispatch ABI. Never ship a GPU driver.
            host = re.compile(r'^(ld-linux|lib(c|m|pthread|dl|rt|resolv|util|nss_[^.]+)\.so|lib(GL|EGL|GLX|GLES|OpenGL|GLdispatch|vulkan|drm|gbm|wayland)[^/]*\.so)')
            files = {library.name: library}
            for line in listing.splitlines():
                match = re.search(r'(?:=>\s+)?(/\S+)\s+\(', line)
                if match:
                    file = Path(match.group(1))
                    if not host.match(file.name): files[file.name] = file
            for filename, file in files.items():
                shutil.copy2(file, stage / filename)
                output = stage / filename
                for needed in subprocess.check_output(['patchelf', '--print-needed', str(output)], text=True).splitlines():
                    if needed.startswith('/') and Path(needed).name in files:
                        subprocess.run(['patchelf', '--replace-needed', needed, Path(needed).name, str(output)], check=True)
                subprocess.run(['patchelf', '--set-rpath', '$ORIGIN', str(output)], check=True)
            manifest = {'library': library.name, 'abi_major': 2, 'platform': name + '-' + arch,
                        'origin': 'installed libmpv with private dependency closure; host libc and graphics drivers',
                        'upstream': 'https://github.com/mpv-player/mpv',
                        'source_versions': subprocess.check_output(['mpv', '--version'], text=True, encoding='utf-8', errors='replace').splitlines()}
        elif system == 'Darwin':
            import build_mpv_macos
            prefix = build_mpv_macos.ensure()
            library = prefix / 'lib/libmpv.2.dylib'
            assert library.is_file(), 'The macOS mpv source build did not install libmpv'
            files, links, pending = {}, {}, [library]
            while pending:
                file = pending.pop()
                if file.name in files:
                    assert files[file.name].resolve() == file.resolve(), 'Conflicting native basenames'
                    continue
                files[file.name] = file
                dependencies = [line.strip().split(' (', 1)[0] for line in subprocess.check_output(['otool', '-L', str(file)], text=True).splitlines()[1:]]
                links[file.name] = []
                for dependency in dependencies:
                    if dependency.startswith(('/System/', '/usr/lib/')): continue
                    dep = Path(dependency.replace('@loader_path', str(file.parent)))
                    if dependency.startswith('@rpath/'):
                        dep = prefix / 'lib' / Path(dependency).name
                    assert dep.is_file(), f'Unresolved mpv dependency: {dependency}'
                    if dep.resolve() == file.resolve(): continue
                    links[file.name].append((dependency, dep.name))
                    pending.append(dep)
            for filename, file in files.items():
                output = stage / filename
                shutil.copy2(file, output); output.chmod(0o755)
                subprocess.run(['install_name_tool', '-id', '@loader_path/' + filename, str(output)], check=True)
                for old, new in links[filename]:
                    subprocess.run(['install_name_tool', '-change', old, '@loader_path/' + new, str(output)], check=True)
                sign_like_packaging(output)
            for license_file in sorted((prefix / 'licenses').iterdir()):
                shutil.copy2(license_file, stage / license_file.name)
            manifest = {'library': library.name, 'abi_major': 2, 'platform': name + '-' + arch,
                        'origin': f'pinned mpv and dependency sources built for macOS {build_mpv_macos.floor()}; rewritten loader paths and ad-hoc signatures',
                        'source_versions': [f"{source['name']} {source['version']}" for source in build_mpv_macos.SOURCES],
                        'upstream': 'https://github.com/mpv-player/mpv'}
            components = []
            for source in build_mpv_macos.SOURCES:
                license_files = sorted(path.name for path in (prefix / 'licenses').glob(f"{source['name']}-*"))
                if not license_files:
                    raise SystemExit(f"{source['name']} shipped without a licence text")
                components.append({
                    'name': source['name'], 'label': source.get('label', source['name']),
                    'version': source['version'], 'licence': source.get('licence', ''),
                    'source': source.get('source', '').strip(),
                    'license_files': license_files,
                })
            manifest['components'] = components
        elif system == 'Windows':
            prefix = Path(os.getenv('VIPTV_MPV_PREFIX', 'C:/msys64/ucrt64'))
            binary = prefix / 'bin'
            library = binary / 'libmpv-2.dll'
            assert library.is_file(), 'Install MSYS2 UCRT64 mpv or set VIPTV_MPV_RUNTIME_DIR'
            objdump = binary / 'objdump.exe'
            available = {p.name.lower(): p for p in binary.glob('*.dll')}
            files, pending = {}, [library]
            while pending:
                file = pending.pop()
                if file.name.lower() in files: continue
                files[file.name.lower()] = file
                listing = subprocess.check_output([str(objdump), '-p', str(file)], text=True)
                for dependency in re.findall(r'DLL Name:\s*(\S+)', listing):
                    key = dependency.lower()
                    if key in available: pending.append(available[key])
                    elif not key.startswith(('api-ms-', 'ext-ms-')):
                        assert (Path(os.environ['WINDIR']) / 'System32' / dependency).is_file(), f'Unresolved DLL: {dependency}'
            for file in files.values(): shutil.copy2(file, stage / file.name)
            manifest = {'library': library.name, 'abi_major': 2, 'platform': name + '-' + arch,
                        'origin': 'MSYS2 UCRT64 mpv with private DLL dependency closure',
                        'source_versions': subprocess.check_output([str(binary / 'mpv.exe'), '--version'], text=True, encoding='utf-8', errors='replace').splitlines(),
                        'upstream': 'https://github.com/mpv-player/mpv'}
            manifest['components'] = record_windows_components(prefix, files, stage)
        else:
            raise SystemExit('Unsupported desktop platform')
        if not args.runtime:
            for license in (ROOT / 'native/mpv').glob('LICENSE*'): shutil.copy2(license, stage / license.name)
            shutil.copy2(ROOT / 'native/mpv/NOTICE.txt', stage / 'NOTICE.txt')
            manifest['files'] = {file.name: sha(file) for file in sorted(stage.iterdir())}
        (stage / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
        if target.exists(): shutil.rmtree(target)
        stage.rename(target)
        desktop_native_cache.store('desktop-mpv', key, target)
        print(f'Bundled {manifest["library"]}: {len(manifest["files"])} checksummed files for {manifest["platform"]}')

if __name__ == '__main__': build()
