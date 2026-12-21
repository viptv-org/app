import importlib.util
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]


def load(name, path):
    spec = importlib.util.spec_from_file_location(name, ROOT / path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


check = load("check_baseline_profile", "tools/check_baseline_profile.py")
merge = load("merge_baseline_profiles", "tools/merge_baseline_profiles.py")


class BaselineProfileCheckTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        self.git("init", "-q")
        self.git("config", "user.email", "fixture@example.invalid")
        self.git("config", "user.name", "fixture")
        (self.root / "composeApp/src").mkdir(parents=True)
        (self.root / "composeApp/src/file.kt").write_text("1\n")
        self.git("add", ".")
        self.git("commit", "-qm", "base")
        self.source = self.git("rev-parse", "HEAD").strip()
        profile = self.root / check.PROFILE_DIR
        profile.mkdir(parents=True)
        (profile / "baseline-prof.txt").write_text(
            "".join(f"SPL{package}ScreenKt;->draw()V\n" for package in check.REQUIRED_PACKAGES)
        )
        (profile / "startup-prof.txt").write_text("SLorg/viptv/experiment/MainActivity;->onCreate()V\n")
        source_file = self.root / check.SOURCE_FILE
        source_file.parent.mkdir(parents=True, exist_ok=True)
        source_file.write_text(self.source + "\n")

    def tearDown(self):
        self.tmp.cleanup()

    def git(self, *args):
        return subprocess.run(["git", *args], cwd=self.root, capture_output=True, text=True, check=True).stdout

    def commit_compose_app(self, count):
        for index in range(count):
            (self.root / "composeApp/src/file.kt").write_text(f"{index}\n")
            self.git("add", ".")
            self.git("commit", "-qm", f"change {index}")

    def test_valid_profile_passes(self):
        errors, stats = check.check(self.root, max_commits=2)
        self.assertEqual(errors, [])
        self.assertEqual(stats["commits_since"], 0)
        self.assertEqual(stats["baseline_rules"], len(check.REQUIRED_PACKAGES))

    def test_missing_key_package_fails(self):
        profile = self.root / check.PROFILE_DIR / "baseline-prof.txt"
        profile.write_text("SLorg/viptv/app/player/PlayerKt;->start()V\n")
        errors, _ = check.check(self.root)
        self.assertTrue(any("org/viptv/app/features/details/" in error for error in errors))

    def test_each_required_package_is_reported(self):
        rules = [f"SPL{package}ScreenKt;->draw()V" for package in check.REQUIRED_PACKAGES]
        self.assertEqual(check.missing_packages(rules), [])
        for index, package in enumerate(check.REQUIRED_PACKAGES):
            self.assertEqual(check.missing_packages(rules[:index] + rules[index + 1:]), [package])

    def test_stale_commit_count_fails(self):
        self.commit_compose_app(3)
        errors, stats = check.check(self.root, max_commits=2)
        self.assertTrue(any("stale" in error for error in errors))
        self.assertEqual(stats["commits_since"], 3)
        errors, _ = check.check(self.root, max_commits=3)
        self.assertEqual(errors, [])

    def test_commits_outside_compose_app_do_not_count(self):
        (self.root / "docs").mkdir()
        (self.root / "docs/a.md").write_text("a\n")
        self.git("add", ".")
        self.git("commit", "-qm", "docs")
        errors, stats = check.check(self.root, max_commits=0)
        self.assertEqual(errors, [])
        self.assertEqual(stats["commits_since"], 0)

    def test_missing_startup_rules_fails(self):
        profile = self.root / check.PROFILE_DIR / "startup-prof.txt"
        profile.write_text("SLandroidx/compose/App;->init()V\n")
        errors, _ = check.check(self.root)
        self.assertTrue(any("startup-prof.txt" in error for error in errors))


class MergeBaselineProfilesTest(unittest.TestCase):
    def test_merges_sorted_unique_rules(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            first = root / "first"
            second = root / "second"
            first.mkdir()
            second.mkdir()
            (first / "baseline-prof.txt").write_text("SLorg/example/B;->b()V\nHSPLorg/example/A;->a()V\n")
            (second / "baseline-prof.txt").write_text("SLorg/example/A;->a()V\nSLorg/example/A;->c()V\n")
            (first / "startup-prof.txt").write_text("SLorg/example/A;->a()V\n")
            (second / "startup-prof.txt").write_text("SLorg/example/B;->b()V\n")
            source = root / "source.txt"
            merge.merge([first, second], root / "out", "a" * 40, source)
            self.assertEqual((root / "out/baseline-prof.txt").read_text(),
                             "HSPLorg/example/A;->a()V\nSLorg/example/A;->c()V\nSLorg/example/B;->b()V\n")
            self.assertEqual((root / "out/startup-prof.txt").read_text(),
                             "SLorg/example/A;->a()V\nSLorg/example/B;->b()V\n")
            self.assertEqual(source.read_text(), "a" * 40 + "\n")


if __name__ == "__main__":
    unittest.main()
