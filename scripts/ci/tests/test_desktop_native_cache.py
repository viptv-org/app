import importlib.util
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch


ROOT = Path(__file__).resolve().parents[3]
spec = importlib.util.spec_from_file_location("desktop_native_cache", ROOT / "tools/desktop_native_cache.py")
cache = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cache)


class DesktopNativeCacheTest(unittest.TestCase):
    def test_store_and_validated_restore_preserves_files_and_mode(self):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            cache_dir = base / "cache"
            src = base / "src"
            dst = base / "dst"
            (src / "sub").mkdir(parents=True)
            exe = src / "sub/worker"
            exe.write_bytes(b"binary-payload")
            exe.chmod(0o755)
            (src / "manifest.json").write_text('{"ok": true}\n')

            with patch.dict(os.environ, {"VIPTV_NATIVE_CACHE_DIR": str(cache_dir)}, clear=False):
                key = cache.compute_key("desktop-torrent", {"rev": "abc"})
                self.assertFalse(cache.restore("desktop-torrent", key, dst))
                cache.store("desktop-torrent", key, src)
                self.assertTrue(cache.restore("desktop-torrent", key, dst))

            self.assertEqual(b"binary-payload", (dst / "sub/worker").read_bytes())
            self.assertTrue(os.access(dst / "sub/worker", os.X_OK))
            self.assertEqual('{"ok": true}\n', (dst / "manifest.json").read_text())

    def test_rejects_tampered_or_mismatched_cache_entry(self):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            cache_dir = base / "cache"
            src = base / "src"
            dst = base / "dst"
            src.mkdir()
            (src / "lib.so").write_bytes(b"original")

            with patch.dict(os.environ, {"VIPTV_NATIVE_CACHE_DIR": str(cache_dir)}, clear=False):
                key = cache.compute_key("desktop-engine", {"rev": "1"})
                cache.store("desktop-engine", key, src)
                entry = cache_dir / "desktop-engine" / key
                (entry / "lib.so").write_bytes(b"tampered")
                self.assertFalse(cache.restore("desktop-engine", key, dst))
                self.assertFalse(dst.exists())

                manifest_path = entry / ".viptv-cache-manifest.json"
                manifest = json.loads(manifest_path.read_text())
                (entry / "lib.so").write_bytes(b"original")
                manifest["key"] = "wrong-key"
                manifest_path.write_text(json.dumps(manifest))
                self.assertFalse(cache.restore("desktop-engine", key, dst))

    def test_ci_disables_default_local_cache_unless_overridden(self):
        with patch.dict(os.environ, {"CI": "true", "GRADLE_USER_HOME": "/tmp/g"}, clear=True):
            self.assertIsNone(cache.cache_root())
        with patch.dict(os.environ, {"CI": "true", "VIPTV_NATIVE_CACHE_DIR": "/tmp/custom"}, clear=True):
            self.assertEqual(Path("/tmp/custom"), cache.cache_root())
        with patch.dict(os.environ, {"GRADLE_USER_HOME": "/tmp/g"}, clear=True):
            self.assertEqual(Path("/tmp/g/viptv-native-cache"), cache.cache_root())


if __name__ == "__main__":
    unittest.main()
