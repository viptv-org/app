"""Build the pinned Rust engine into platform packaging inputs."""
from pathlib import Path
import argparse
import json
import os
import platform
import shutil
import subprocess

import desktop_native_cache
from macos_signing import sign_like_packaging

parser = argparse.ArgumentParser()
parser.add_argument("target", choices=["desktop", "android"])
# Every shipped Android ABI; androidApp passes -Pviptv.abis through here.
ANDROID_ABIS = ["armeabi-v7a", "arm64-v8a", "x86_64"]
parser.add_argument("--abis", default=",".join(ANDROID_ABIS), help="comma-separated Android ABIs to build (android only)")
args = parser.parse_args()
abis = [abi.strip() for abi in args.abis.split(",") if abi.strip()]
unknown = sorted(set(abis) - set(ANDROID_ABIS))
if not abis or unknown:
    parser.error(f"--abis: unknown ABI {', '.join(unknown) or '(empty)'}; supported: {', '.join(ANDROID_ABIS)}")
root = Path(__file__).resolve().parents[1]
core = root / "native/core"
pins = json.loads((root / "tools/android-toolchains.json").read_text())
env = os.environ.copy()
env["CARGO_TARGET_DIR"] = env.get("VIPTV_CARGO_TARGET_DIR", str(root / "build/rust"))
env.setdefault("CARGO_BUILD_JOBS", str(min(8, os.cpu_count() or 1)))
env.setdefault("CARGO_PROFILE_DEV_DEBUG", "0")
env.setdefault("CARGO_INCREMENTAL", "0")
features = "vsources-runtime,live-runtime,os-secrets" if args.target == "desktop" else pins["engine-features"]
deployment_target = (root / "tools/macos-deployment-target.txt").read_text().strip()
build = ["rustc", "--crate-type", "cdylib", "--release", "--manifest-path", str(core / "Cargo.toml"), "--locked", "-p", "viptv-core", "--features", features, "--lib"]
if args.target == "android":
    if env.get("VIPTV_CARGO_NDK_DIR"):
        env["PATH"] = env["VIPTV_CARGO_NDK_DIR"] + os.pathsep + env["PATH"]
    sdk = env.get("ANDROID_SDK_ROOT") or env.get("ANDROID_HOME")
    properties = root / "local.properties"
    if not sdk and properties.exists():
        sdk = next((v.split("=", 1)[1] for v in properties.read_text().splitlines() if v.startswith("sdk.dir=")), None)
    if not sdk:
        raise SystemExit("Android SDK location is missing")
    if "ANDROID_NDK_HOME" not in env:
        ndks = [Path(sdk) / "ndk" / pins["ndk"]]
        ndks = [ndk for ndk in ndks if ndk.is_dir()]
        if not ndks:
            raise SystemExit("Android NDK is missing")
        env["ANDROID_NDK_HOME"] = str(ndks[-1])
    output = root / "androidApp/build/generated/rustJni"
    # Drop libraries of ABIs this build no longer selects; cargo keeps their objects cached.
    shutil.rmtree(output, ignore_errors=True)
    if pins["android-api"] >= 23:
        build += ["--", "-Clink-arg=-Wl,--pack-dyn-relocs=android", "-Clink-arg=-Wl,--icf=safe"]
    targets = [flag for abi in abis for flag in ("-t", abi)]
    subprocess.run(["cargo", "ndk", *targets, "--platform", str(pins["android-api"]), "-o", str(output), *build], cwd=core, env=env, check=True)
    notices = root / "androidApp/build/generated/subtitleLicenses/licenses"
    notices.mkdir(parents=True, exist_ok=True)
    shutil.copy2(core / "THIRD_PARTY_LICENSES/webrtc-vad.txt", notices / "webrtc-vad.LICENSE")
    shutil.copy2(core / "crates/viptv-vad/vendor/source-manifest.json", notices / "webrtc-vad-source.json")
    shutil.copy2(core / "crates/viptv-vad/vendor/patches/48k-input-offset.patch", notices / "webrtc-vad-48k.patch")
else:
    system = platform.system()
    arch = "aarch64" if platform.machine().lower() in ["arm64", "aarch64"] else "x86-64"
    prefix, library = {
        "Linux": ("linux", "libviptv_core.so"),
        "Darwin": ("darwin", "libviptv_core.dylib"),
        "Windows": ("win32", "viptv_core.dll"),
    }[system]
    output = root / "composeApp/build/nativeResources" / f"{prefix}-{arch}"
    if system == "Darwin":
        env.setdefault("MACOSX_DEPLOYMENT_TARGET", deployment_target)
    cache_key = None
    if desktop_native_cache.cache_root() is not None:
        excluded = {".git", "target", "__pycache__", "generated"}
        files = {
            name: desktop_native_cache.file_sha256(root / name)
            for name in ("tools/build_engine.py", "tools/macos_signing.py", "tools/desktop_native_cache.py")
        }
        for directory, children, names in os.walk(core):
            children[:] = sorted(c for c in children if c not in excluded)
            for name in sorted(names):
                path = Path(directory) / name
                if path.is_file():
                    files[path.relative_to(root).as_posix()] = desktop_native_cache.file_sha256(path)
        rustc = subprocess.check_output([env.get("RUSTC", "rustc"), "-vV"], text=True, env=env).strip()
        env_prefixes = ("RUSTFLAGS", "CARGO_ENCODED_RUSTFLAGS", "CARGO_PROFILE_", "CC", "CXX", "CFLAGS", "CXXFLAGS", "LDFLAGS", "PKG_CONFIG_")
        build_env = {k: v for k, v in env.items() if k.startswith(env_prefixes) or k == "MACOSX_DEPLOYMENT_TARGET"}
        cache_key = desktop_native_cache.compute_key(
            "desktop-engine",
            {"system": system, "arch": arch, "features": features, "rustc": rustc, "files": files, "env": build_env},
        )
        if desktop_native_cache.restore("desktop-engine", cache_key, output) and (output / library).is_file():
            print(f"desktop-engine: validated native cache hit ({cache_key[:12]})", flush=True)
            raise SystemExit(0)
    subprocess.run(["cargo", *build], env=env, check=True)
    output.mkdir(parents=True, exist_ok=True)
    shutil.copy2(Path(env["CARGO_TARGET_DIR"]) / "release" / library, output / library)
    if system == "Darwin":
        sign_like_packaging(output / library)
    if cache_key is not None:
        desktop_native_cache.store("desktop-engine", cache_key, output)
