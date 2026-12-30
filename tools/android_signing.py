import argparse
import base64
import binascii
import hashlib
import os
import re
import shutil
import subprocess
import sys
import tempfile
from concurrent.futures import ThreadPoolExecutor
from zipfile import BadZipFile, ZipFile
from pathlib import Path

EXPECTED_CERT_SHA256 = 'FBD4A7625A283F84CA956DCE0F1E6EB8F6601AB305D087EBA57D083015662DB5'
CREDENTIALS = (
    'ANDROID_RELEASE_KEYSTORE_BASE64',
    'ANDROID_RELEASE_STORE_PASSWORD',
    'ANDROID_RELEASE_KEY_ALIAS',
    'ANDROID_RELEASE_KEY_PASSWORD',
)


def prepare(destination: Path):
    missing = [name for name in CREDENTIALS if not os.environ.get(name)]
    if missing:
        raise ValueError(f'Missing release signing credentials: {", ".join(missing)}')
    encoded = ''.join(os.environ['ANDROID_RELEASE_KEYSTORE_BASE64'].split())
    data = base64.b64decode(encoded, validate=True)
    descriptor = os.open(destination, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    try:
        with os.fdopen(descriptor, 'wb') as output:
            output.write(data)
        certificate = subprocess.run([
            'keytool', '-exportcert', '-keystore', str(destination),
            '-alias', os.environ['ANDROID_RELEASE_KEY_ALIAS'],
            '-storepass:env', 'ANDROID_RELEASE_STORE_PASSWORD',
        ], check=True, capture_output=True, stdin=subprocess.DEVNULL).stdout
        if hashlib.sha256(certificate).hexdigest().upper() != EXPECTED_CERT_SHA256:
            raise ValueError('Release signing certificate does not match the pinned release identity')
        subprocess.run([
            'keytool', '-certreq', '-keystore', str(destination),
            '-alias', os.environ['ANDROID_RELEASE_KEY_ALIAS'],
            '-storepass:env', 'ANDROID_RELEASE_STORE_PASSWORD',
            '-keypass:env', 'ANDROID_RELEASE_KEY_PASSWORD',
        ], check=True, capture_output=True, stdin=subprocess.DEVNULL)
    except BaseException:
        destination.unlink(missing_ok=True)
        raise


def sdk_tool(name: str) -> str:
    found = shutil.which(name)
    if found:
        return found
    for sdk in (os.environ.get('ANDROID_HOME'), os.environ.get('ANDROID_SDK_ROOT'), Path.home() / 'Android/Sdk'):
        if sdk:
            candidates = sorted((Path(sdk) / 'build-tools').glob(f'*/{name}'))
            if candidates:
                return str(candidates[-1])
    raise ValueError(f'{name} not found: set ANDROID_HOME or add Android build-tools to PATH')


def verify_apk(apk: Path, ref: str = 'HEAD'):
    verification = subprocess.run([
        sdk_tool('apksigner'), 'verify', '--verbose', '--print-certs', str(apk),
    ], check=True, capture_output=True, text=True).stdout
    signer_counts = re.findall(r'^Number of signers: (\d+)$', verification, re.M)
    certificates = {value.upper() for value in re.findall(r'^.*certificate SHA-256 digest: ([0-9a-fA-F]{64})$', verification, re.M)}
    if signer_counts != ['1'] or certificates != {EXPECTED_CERT_SHA256}:
        raise ValueError('APK signing certificate does not match the pinned release identity')
    root = Path(__file__).resolve().parents[1]
    def git(*arguments):
        return subprocess.check_output(['git', *arguments], cwd=root, text=True).strip()
    if git('rev-parse', '--is-shallow-repository') != 'false':
        raise ValueError('APK version verification requires full git history')
    count = int(git('rev-list', '--count', ref))
    expected = ('org.viptv.experiment', str(1000 + count), f'0.1.{count}+{git("rev-parse", "--short=7", ref + "^{commit}")}')
    badging = subprocess.run([sdk_tool('aapt2'), 'dump', 'badging', str(apk)], check=True, capture_output=True, text=True).stdout
    identity = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'", badging, re.M)
    if not identity or identity.groups() != expected:
        raise ValueError(f'APK identity does not match checkout: expected {expected}')
    return expected


def compact_apk(apk: Path, keystore: Path):
    verify_apk(apk)
    with tempfile.TemporaryDirectory(dir=apk.parent) as directory:
        aligned = Path(directory) / 'aligned.apk'
        signed = Path(directory) / 'signed.apk'
        subprocess.run([sdk_tool('zipalign'), '-z', '-P', '16', '4', str(apk), str(aligned)], check=True)
        subprocess.run([
            sdk_tool('apksigner'), 'sign', '--ks', str(keystore),
            '--ks-key-alias', os.environ['ANDROID_RELEASE_KEY_ALIAS'],
            '--ks-pass', 'env:ANDROID_RELEASE_STORE_PASSWORD',
            '--key-pass', 'env:ANDROID_RELEASE_KEY_PASSWORD',
            # API 26+ Gradle releases have no JAR signatures. Preserve the ZIP entry list.
            '--v1-signing-enabled', 'false', '--v2-signing-enabled', 'true',
            '--v4-signing-enabled', 'false', '--out', str(signed), str(aligned),
        ], check=True, capture_output=True, stdin=subprocess.DEVNULL)
        verify_apk(signed)
        subprocess.run([sdk_tool('zipalign'), '-c', '-P', '16', '4', str(signed)], check=True)
        with ZipFile(apk) as original, ZipFile(signed) as candidate:
            if original.namelist() != candidate.namelist():
                raise ValueError('Recompression changed the APK entry list')
            for a, b in zip(original.infolist(), candidate.infolist()):
                if a.compress_type != b.compress_type or original.read(a) != candidate.read(b):
                    raise ValueError(f'Recompression changed APK payload: {a.filename}')
        before = apk.stat().st_size
        if signed.stat().st_size < before:
            signed.replace(apk)
        print(f'{apk.name}: {before} -> {apk.stat().st_size} bytes')


def main():
    parser = argparse.ArgumentParser(description='Prepare the stable Android release key or verify a release APK')
    commands = parser.add_subparsers(dest='command', required=True)
    commands.add_parser('prepare').add_argument('keystore', type=Path)
    commands.add_parser('verify').add_argument('apk', type=Path)
    compact = commands.add_parser('compact', help='Losslessly optimize and re-sign verified release APKs')
    compact.add_argument('keystore', type=Path)
    compact.add_argument('apks', type=Path, nargs='+')
    arguments = parser.parse_args()
    try:
        if arguments.command == 'prepare':
            prepare(arguments.keystore)
            print(f'Verified release certificate SHA256 {EXPECTED_CERT_SHA256}')
        elif arguments.command == 'compact':
            with ThreadPoolExecutor(max_workers=min(4, os.cpu_count() or 1)) as pool:
                list(pool.map(lambda path: compact_apk(path, arguments.keystore), arguments.apks))
        else:
            package, code, name = verify_apk(arguments.apk)
            print(f'Verified {package} versionCode={code} versionName={name} certificateSHA256={EXPECTED_CERT_SHA256}')
    except (ValueError, binascii.Error, OSError, BadZipFile, subprocess.CalledProcessError) as error:
        if isinstance(error, subprocess.CalledProcessError):
            sys.exit('Android signing tool failed; check credentials, keystore and APK integrity')
        sys.exit(str(error))


if __name__ == '__main__':
    main()
