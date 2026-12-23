import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "check_reflective_constructors.py"

MANIFEST = """<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="org.example">
    <application>
        <service android:name="com.google.mlkit.common.internal.MlKitComponentDiscoveryService">
            <meta-data
                android:name="com.google.firebase.components:com.google.mlkit.vision.barcode.internal.BarcodeRegistrar"
                android:value="com.google.firebase.components.ComponentRegistrar" />
        </service>
        <service android:name="com.google.android.datatransport.runtime.backends.TransportBackendDiscovery">
            <meta-data
                android:name="backend:com.google.android.datatransport.cct.CctBackendFactory"
                android:value="cct" />
        </service>
        <provider android:name="androidx.startup.InitializationProvider">
            <meta-data
                android:name="androidx.lifecycle.ProcessLifecycleInitializer"
                android:value="androidx.startup" />
        </provider>
        <service android:name="androidx.credentials.playservices.CredentialProviderMetadataHolder">
            <meta-data
                android:name="androidx.credentials.CREDENTIAL_PROVIDER_KEY"
                android:value="androidx.credentials.playservices.CredentialProviderPlayServicesImpl" />
        </service>
        <meta-data android:name="com.google.android.gms.version" android:value="@integer/google_play_services_version" />
    </application>
</manifest>
"""

ALL_SEEDS = """com.google.mlkit.vision.barcode.internal.BarcodeRegistrar
com.google.mlkit.vision.barcode.internal.BarcodeRegistrar: BarcodeRegistrar()
com.google.android.datatransport.cct.CctBackendFactory: CctBackendFactory()
androidx.lifecycle.ProcessLifecycleInitializer: ProcessLifecycleInitializer()
androidx.credentials.playservices.CredentialProviderPlayServicesImpl: CredentialProviderPlayServicesImpl(android.content.Context)
"""


def run_check(manifest: str, seeds: str) -> subprocess.CompletedProcess:
    with tempfile.TemporaryDirectory() as directory:
        manifest_path = Path(directory) / "AndroidManifest.xml"
        seeds_path = Path(directory) / "seeds.txt"
        manifest_path.write_text(manifest)
        seeds_path.write_text(seeds)
        return subprocess.run(
            [sys.executable, str(SCRIPT), str(manifest_path), str(seeds_path)],
            capture_output=True,
            text=True,
        )


class CheckReflectiveConstructorsTest(unittest.TestCase):
    def test_passes_when_every_declared_component_keeps_its_no_arg_constructor(self):
        result = run_check(MANIFEST, ALL_SEEDS)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("4", result.stdout)

    def test_fails_when_r8_kept_only_the_registrar_class(self):
        seeds = ALL_SEEDS.replace(
            "com.google.mlkit.vision.barcode.internal.BarcodeRegistrar: BarcodeRegistrar()\n", ""
        )
        result = run_check(MANIFEST, seeds)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("com.google.mlkit.vision.barcode.internal.BarcodeRegistrar", result.stdout + result.stderr)

    def test_fails_for_each_reflective_kind(self):
        for kept in ALL_SEEDS.splitlines():
            if ": " not in kept:
                continue
            with self.subTest(missing=kept):
                result = run_check(MANIFEST, ALL_SEEDS.replace(kept + "\n", ""))
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(kept.split(":")[0], result.stdout + result.stderr)

    def test_only_the_constructor_the_library_calls_counts(self):
        for kept, other in (
            ("CctBackendFactory()", "CctBackendFactory(android.content.Context)"),
            ("CredentialProviderPlayServicesImpl(android.content.Context)", "CredentialProviderPlayServicesImpl()"),
        ):
            with self.subTest(kept=other):
                self.assertNotEqual(run_check(MANIFEST, ALL_SEEDS.replace(kept, other)).returncode, 0)

    def test_fails_when_the_manifest_declares_no_components(self):
        manifest = '<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application/></manifest>'
        self.assertNotEqual(run_check(manifest, ALL_SEEDS).returncode, 0)


if __name__ == "__main__":
    unittest.main()
