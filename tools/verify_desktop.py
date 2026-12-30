"""Check Native Image inputs and run the packaged native launcher, mpv renderer and Rust engine."""
from pathlib import Path
import argparse,hashlib,json,os,platform,plistlib,re,signal,subprocess,tempfile,time,zipfile
import array
import wave

MACOS_MIN_VERSION = (Path(__file__).resolve().parents[1] / 'tools/macos-deployment-target.txt').read_text().strip()
MACOS_PLIST = {
    'CFBundleName': 'VIPTV',
    'CFBundleDisplayName': 'VIPTV',
    'CFBundleIdentifier': 'org.viptv.app',
    'LSApplicationCategoryType': 'public.app-category.entertainment',
    'LSMinimumSystemVersion': MACOS_MIN_VERSION,
    'NSLocalNetworkUsageDescription': 'VIPTV searches your local network only to find your TV.',
}
MACOS_LAUNCHER_OPTIONS = (
    '-Dapple.awt.application.appearance=NSAppearanceNameDarkAqua',
    '-Dapple.awt.application.name=VIPTV',
    '-Xdock:name=VIPTV',
)

def verify_macos_bundle(image):
    plists=[p for p in image.rglob('Info.plist') if p.parent.name=='Contents' and p.parent.parent.name.endswith('.app')]
    assert len(plists)==1,f'Expected one macOS app Info.plist, found {len(plists)}'
    info=plistlib.loads(plists[0].read_bytes())
    for key,value in MACOS_PLIST.items():
        assert info.get(key)==value,f'{key} is {info.get(key)!r}, expected {value!r}'
    assert info.get('NSRequiresAquaSystemAppearance') is False,'NSRequiresAquaSystemAppearance must be false'
    cfgs=list((plists[0].parent/'app').glob('*.cfg'))
    assert len(cfgs)==1,f'Expected one macOS launcher config, found {len(cfgs)}'
    options={line.strip() for line in cfgs[0].read_text().splitlines()}
    for option in MACOS_LAUNCHER_OPTIONS:
        assert f'java-options={option}' in options,f'Launcher config is missing {option}'

THREAD_DUMP_WAIT = 2.0

def _read_output(stream):
    stream.seek(0)
    return stream.read().decode('utf-8',errors='replace')

def _print_output(stdout,stderr):
    for chunk in (stdout,stderr):
        if chunk:print(chunk,end='' if chunk.endswith('\n') else '\n')

def _stop_process_tree(process):
    if os.name=='nt':
        subprocess.run(['taskkill','/PID',str(process.pid),'/T','/F'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        if process.poll() is None:process.kill()
    else:
        try:os.killpg(process.pid,signal.SIGKILL)
        except ProcessLookupError:pass
        if process.poll() is None:
            try:process.kill()
            except ProcessLookupError:pass
    try:process.wait(timeout=10)
    except subprocess.TimeoutExpired:
        process.kill();process.wait()

def _run_launcher_once(launcher,env,timeout):
    stdout_file=tempfile.TemporaryFile();stderr_file=tempfile.TemporaryFile()
    started=time.monotonic()
    options={'stdout':stdout_file,'stderr':stderr_file}
    if os.name=='nt':options['creationflags']=getattr(subprocess,'CREATE_NEW_PROCESS_GROUP',0)
    else:options['start_new_session']=True
    try:
        process=subprocess.Popen([str(launcher)],env=env,**options)
        timed_out=False
        try:process.wait(timeout=timeout)
        except subprocess.TimeoutExpired:
            timed_out=True
            if os.name!='nt':
                try:process.send_signal(signal.SIGQUIT)
                except ProcessLookupError:pass
                try:process.wait(timeout=THREAD_DUMP_WAIT)
                except subprocess.TimeoutExpired:pass
            _stop_process_tree(process)
        elapsed=time.monotonic()-started
        return timed_out,process.returncode,_read_output(stdout_file),_read_output(stderr_file),elapsed
    finally:
        stdout_file.close();stderr_file.close()

JVM_BUILD = re.compile(rb'JRE \(([^)\0]+)\), built on [^\0]*? with ([^\0\n]+)')

def packaging_jdk_advice(launcher,output):
    jvm=Path(launcher).resolve().parents[1]/'lib/runtime/lib/server/libjvm.so'
    if 'pure virtual' not in output.lower() or not jvm.is_file():return ''
    data=jvm.read_bytes();build=JVM_BUILD.search(data)
    if not build:return ''
    version,compiler=(value.decode(errors='replace') for value in build.groups())
    if b'Eclipse Adoptium' in data:return f'. The package was made with Temurin {version} ({compiler})'
    return (f'. The package was made with OpenJDK {version} ({compiler}), which is not Temurin.'
            ' Some distributions build a launcher that aborts like this: point JAVA_HOME at Temurin 21 and package again')

def run_launcher(launcher,env,*,step,timeout,result_path,expected_result,failure_message,result_message=None,crash_markers=()):
    result_message=result_message or failure_message
    for attempt in (1,2):
        try:result_path.unlink()
        except FileNotFoundError:pass
        timed_out,returncode,stdout,stderr,elapsed=_run_launcher_once(launcher,env,timeout)
        if timed_out:
            print(f'Packaged {step} start timed out after {elapsed:.1f}s; process tree stopped')
            if os.name=='nt':print('Thread dump unavailable on Windows; showing output so far')
            _print_output(stdout,stderr)
            if attempt==1:
                print(f'WARNING: packaged {step} start timed out after {elapsed:.1f}s; retrying once')
                continue
            raise SystemExit(f'Packaged {step} start timed out after {elapsed:.1f}s on the retry')
        if returncode or any(marker in stderr.lower() for marker in crash_markers):
            print(f'Packaged {step} start failed with exit code {returncode} after {elapsed:.1f}s')
            _print_output(stdout,stderr)
            raise SystemExit(f'{failure_message} (step {step}, exit {returncode}, {elapsed:.1f}s)'+packaging_jdk_advice(launcher,stderr))
        try:actual=result_path.read_text().strip() if result_path.is_file() else None
        except (OSError,UnicodeDecodeError):actual=None
        if actual!=expected_result:
            print(f'Packaged {step} start completed in {elapsed:.1f}s without the expected result')
            _print_output(stdout,stderr)
            raise SystemExit(f'{result_message} (step {step}, {elapsed:.1f}s)')
        if attempt==2:print(f'WARNING: packaged {step} start passed on the retry in {elapsed:.1f}s')
        return elapsed

def stereo_output(path):
    with wave.open(str(path), "rb") as pcm:
        assert pcm.getnchannels() == 2 and pcm.getsampwidth() == 2, f"{path.name}: expected stereo 16-bit PCM"
        samples = array.array("h", pcm.readframes(pcm.getframerate()))
    if os.sys.byteorder == "big":
        samples.byteswap()
    assert len(samples) >= 2048, f"{path.name}: too few decoded samples"
    for channel in (samples[::2], samples[1::2]):
        assert max(map(abs, channel)) > 1000, f"{path.name}: silent stereo channel"


def software_playback_report(launcher, directory, media, capture_pcm):
    result, report = directory / "local-decode-result.txt", directory / "local-decode-report.txt"
    env = dict(os.environ, VIPTV_MPV_SMOKE_TEST=str(result), VIPTV_MPV_SMOKE_REPORT=str(report),
               VIPTV_MPV_SMOKE_MEDIA=";".join(map(str, media)), VIPTV_MPV_SMOKE_SOFTWARE="1")
    if capture_pcm:
        env["VIPTV_MPV_SMOKE_PCM_DIR"] = str(directory)
    else:
        env.pop("VIPTV_MPV_SMOKE_PCM_DIR", None)
    run_launcher(launcher, env, step="software playback", timeout=160, result_path=result,
                 expected_result="verified-mpv-runtime", failure_message="Packaged software playback failed")
    entries = {}
    for line in report.read_text(encoding="utf-8").splitlines():
        fields = dict(field.split("=", 1) for field in line.split("\t"))
        entries[Path(fields.pop("media"))] = fields
    return entries


def verify_software_playback(launcher, root, directory):
    fixtures = root / "tools/playback-fixtures"
    base_fixtures = root / "tools/linux-mpv/fixtures"
    cases = {
        fixtures / "hi10-dts.mkv": {"vcodec": "h264", "acodec": "dts", "pixfmt": "yuv420p10", "channels": "2"},
        fixtures / "hi10-truehd.mkv": {"vcodec": "h264", "acodec": "truehd", "pixfmt": "yuv420p10", "channels": "2"},
        fixtures / "hi10-flac.mkv": {"vcodec": "h264", "acodec": "flac", "pixfmt": "yuv420p10", "channels": "2",
                                    "sub": "VIPTV local subtitle", "subcodec": "subrip"},
        fixtures / "hi10-eac3.mkv": {"vcodec": "h264", "acodec": "eac3", "pixfmt": "yuv420p10", "channels": "2",
                                    "sub": "VIPTV local subtitle", "subcodec": "subrip"},
        base_fixtures / "av1.mkv": {"vcodec": "av1"},
        base_fixtures / "hevc10-pq.mkv": {"vcodec": "hevc", "gamma": "pq", "tonemapped": "true"},
    }
    entries = software_playback_report(launcher, directory, cases, capture_pcm=True)
    for path, expected in cases.items():
        entry = entries.get(path)
        assert entry, f"{path.name}: missing playback report"
        assert entry["picture"] == "true" and int(entry["frames"]) >= 2 and entry["hwdec"] == "no", entry
        for field, value in expected.items():
            assert value in entry[field], f"{path.name}: {field} was {entry[field]!r}, expected {value!r}"
        if "tonemapped" in expected:
            assert entry["outputgamma"] and entry["outputgamma"] not in ("pq", "hlg"), entry
        if "channels" in expected:
            stereo_output(directory / (path.name + ".wav"))
        print(f"Packaged software playback {path.name}: {entry['vcodec']} {entry['acodec']} {entry['frames']} frames")
    flac = fixtures / "hi10-flac.mkv"
    surround = software_playback_report(launcher, directory, [flac], capture_pcm=False)[flac]
    assert surround["channels"] == "6", f"The default output lost the 5.1 speaker layout: {surround}"
    print("Packaged software playback kept 5.1 on a surround-capable output")


def verify_native_build(launcher, config, expected_slug=""):
    options = dict(re.findall(r'^java-options=-D(viptv\.[\w.]+)=(.*)$', config.read_text(), re.M))
    expected = "\n".join([options["viptv.version.code"], options["viptv.version.name"],
                          options.get("viptv.update.feed", ""), options.get("viptv.update.fallback", ""), expected_slug])
    with tempfile.TemporaryDirectory(prefix="viptv-build-") as temporary:
        result = Path(temporary) / "build.txt"
        run_launcher(launcher, dict(os.environ, VIPTV_DESKTOP_BUILD_RESULT=str(result)), step="native version",
                     timeout=30, result_path=result, expected_result=expected.strip(),
                     failure_message="Native build version, feed or installed update channel is wrong")
    print(f"Verified native {options['viptv.version.name']} ({expected_slug or 'uninstalled'})")
    return options


def main():
    root=Path(__file__).resolve().parents[1]
    parser=argparse.ArgumentParser();parser.add_argument('--image',type=Path);parser.add_argument('--receipt',type=Path);parser.add_argument('--allow-candidate',action='store_true');args=parser.parse_args()
    image=(args.image or root/'composeApp/build/native-image').resolve()
    inputs=root/'composeApp/build/native-image-input'
    assert not any(image.rglob('*.jar')) and not any(image.rglob('modules')), 'JVM distribution in native image'
    launchers=[p for p in image.rglob('*') if p.is_file() and (p == image/'VIPTV.exe' or p == image/'bin/VIPTV')]
    if len(launchers)!=1:raise SystemExit(f'Expected one packaged launcher, found{len(launchers)}')
    launcher=launchers[0];arch='aarch64' if platform.machine().lower() in ['aarch64','arm64'] else 'x86-64';system=platform.system();prefix,library={'Linux':('linux','libviptv_core.so'),'Darwin':('darwin','libviptv_core.dylib'),'Windows':('win32','viptv_core.dll')}[system];resource=prefix+'-'+arch+'/'+library
    build_options=verify_native_build(launcher, inputs/'VIPTV.cfg')
    sha=lambda b:hashlib.sha256(b).hexdigest()
    expected=root/'composeApp/build/nativeResources'/resource
    if system == "Linux":
        from stage_linux_engine import release_engine
        with tempfile.TemporaryDirectory() as scratch:
            expected_hash=sha(release_engine(expected, Path(scratch)).read_bytes())
    else:
        expected_hash=sha(expected.read_bytes())
    native=[];jar_hashes={}
    mpv_prefix='mpv-runtime/'+prefix+'-'+arch+'/'
    mpv_expected=json.loads((root/'composeApp/build/mpvResources'/mpv_prefix/'manifest.json').read_text());mpv_seen=[]
    torrent_prefix='torrent-runtime/'+prefix+'-'+arch+'/'
    torrent_name='torrent-worker.exe' if system=='Windows' else 'torrent-worker'
    torrent_input=root/'composeApp/build/torrentResources'/torrent_prefix
    torrent_expected=json.loads((torrent_input/'worker.json').read_text());torrent_seen=[]
    assert not torrent_expected['qualification_only'] or args.allow_candidate,'Qualification-only worker cannot pass release package verification'
    assert args.allow_candidate or torrent_expected['revision']==(root/'TORRENT_RUNTIME_REF').read_text().strip(),'Torrent worker revision differs from pin'
    for p in inputs.rglob('*.jar'):
     h=sha(p.read_bytes());jar_hashes[p.name]=h
     assert 'kiteplayer' not in p.name.lower() and 'kiteffmpeg' not in p.name.lower(),'Retired player dependency in package'
     with zipfile.ZipFile(p) as z:
      assert not any(n.startswith('io/github/yuroyami/kiteplayer/') for n in z.namelist()),'Retired player classes in package'
      if mpv_prefix+'manifest.json' in z.namelist():
       manifest=json.loads(z.read(mpv_prefix+'manifest.json'));assert manifest==mpv_expected
       assert manifest['library'] in manifest['files'] and manifest['abi_major']==2
       for name,digest in manifest['files'].items():assert sha(z.read(mpv_prefix+name))==digest,'Packaged mpv native bytes differ from manifest'
       if system=='Windows':
        from verify_mpv_windows_runtime import manifest_problems
        sizes={name:z.getinfo(mpv_prefix+name).file_size for name in manifest['files']}
        issues=manifest_problems(manifest,sizes)
        if issues:print('\n'.join(issues));raise SystemExit('Windows mpv runtime carries code the player never runs or exceeds the size budget')
       mpv_seen.append(manifest)
      if resource in z.namelist():native.append({'jar':str(p.relative_to(inputs)),'jar_sha256':h,'sha256':sha(z.read(resource))})
      if torrent_prefix+'worker.json' in z.namelist():
       manifest=json.loads(z.read(torrent_prefix+'worker.json'))
       assert manifest==torrent_expected and sha(z.read(torrent_prefix+torrent_name))==manifest['sha256'],'Packaged torrent worker differs from build input'
       torrent_seen.append(manifest)
    assert len(native)==1 and native[0]['sha256']==expected_hash,'Packaged Rust resource differs from current platform packaging input'
    assert len(mpv_seen)==1,'Expected exactly one checksummed mpv runtime'
    if system=='Linux':
     from linux_desktop_check import check_linux_image
     issues=check_linux_image(image)+check_linux_image(inputs)
     if issues:print('\n'.join(issues));raise SystemExit('Linux x86-64 glibc floor and baseline ISA check failed')
    assert len(torrent_seen)==1,'Expected exactly one packaged torrent worker'
    with tempfile.TemporaryDirectory(prefix='viptv-packaged-smoke-') as temporary:
     result=Path(temporary)/'result.txt';env=os.environ.copy();env.update({'VIPTV_ENGINE_SMOKE_TEST':'1','VIPTV_ENGINE_SMOKE_RESULT':str(result)})
     start=time.monotonic()
     run_launcher(launcher,env,step='engine smoke',timeout=60,result_path=result,expected_result='verified-local-engine',failure_message='Packaged launcher/native shutdown failed',result_message='Packaged SQLite/profile diagnostic did not complete',crash_markers=('pure virtual','fatal error','terminate called'))
     torrent_result=Path(temporary)/'torrent-result.txt'
     torrent_env=os.environ.copy();torrent_env.update(VIPTV_TORRENT_SMOKE_TEST=str(torrent_result))
     run_launcher(launcher,torrent_env,step='torrent smoke',timeout=30,result_path=torrent_result,expected_result='verified-torrent-worker',failure_message='Packaged torrent control/cache lifecycle failed')
     receipt={'image':str(image),'launcher_sha256':sha(launcher.read_bytes()),'native_build':build_options,'native_resource':native[0],'current_native_input_sha256':expected_hash,'mpv_runtime':mpv_seen[0],'launcher_native_sqlite_smoke_passed':True,'smoke_seconds':round(time.monotonic()-start,3),'physical_device_or_user_vault_access':False,'scope':'Executed current host platform only; does not qualify unavailable Windows/macOS runners or package-manager installation.'}
     mpv_result=Path(temporary)/'mpv-result.txt'
     mpv_env={**os.environ,'VIPTV_MPV_SMOKE_TEST':str(mpv_result)}
     if system=='Linux':mpv_env['VIPTV_MPV_SMOKE_MEDIA']=f"{root/'tools/linux-mpv/fixtures/h264-aac.mp4'};{root/'tools/playback-fixtures/teletext.ts'}"
     mpv_started=time.monotonic()
     run_launcher(launcher,mpv_env,step='mpv smoke',timeout=60,result_path=mpv_result,expected_result='verified-mpv-runtime',failure_message='Packaged mpv load/render/shutdown failed')
     receipt['mpv_first_play_seconds']=round(time.monotonic()-mpv_started,3)
     receipt['mpv_runtime_lifecycle_passed']=True
     verify_software_playback(launcher,root,Path(temporary))
     print(f"mpv first play with a fresh cache: {receipt['mpv_first_play_seconds']}s")
     receipt['linux_x86_64_floor_and_baseline_passed']=system=='Linux'
     if system=='Darwin':
      for flag,expected in [(None,'verified-mac-now-playing'),('0','mac-now-playing-disabled')]:
       now_playing_result=Path(temporary)/f'now-playing-{flag or "on"}.txt';now_playing_env={**os.environ,'VIPTV_MAC_NOW_PLAYING_SMOKE_TEST':str(now_playing_result)};now_playing_env.pop('VIPTV_MAC_NOW_PLAYING',None)
       if flag:now_playing_env['VIPTV_MAC_NOW_PLAYING']=flag
       run_launcher(launcher,now_playing_env,step=f'macOS Now Playing ({flag or "on"})',timeout=60,result_path=now_playing_result,expected_result=expected,failure_message=f'Packaged macOS Now Playing smoke failed, expected {expected}')
      receipt['mac_now_playing_lifecycle_passed']=True
     receipt['torrent_worker']=torrent_seen[0];receipt['torrent_worker_lifecycle_passed']=True
     if args.receipt:args.receipt.parent.mkdir(parents=True,exist_ok=True);args.receipt.write_text(json.dumps(receipt,indent=2)+'\n')
    print('Native launcher, checksummed mpv renderer and Rust/SQLite engine verified')

if __name__=='__main__':
    main()
