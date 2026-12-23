import importlib.util
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[3]


def git(*args, cwd):
    subprocess.run(["git", "-C", str(cwd), *args], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def load(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class PlaybackGatewayTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.base = Path(directory.name)
        self.org = self.base / "org"
        self.main = self.org / "app"
        (self.main / "tools").mkdir(parents=True)
        git("init", "--quiet", cwd=self.main)
        git("-c", "user.name=Test", "-c", "user.email=test@example.com", "commit", "--allow-empty", "--quiet", "-m", "init", cwd=self.main)
        self.worktree = self.base / "another-disk" / "app"
        self.worktree.parent.mkdir()
        git("worktree", "add", "--quiet", "--detach", str(self.worktree), cwd=self.main)
        (self.worktree / "tools").mkdir()
        for checkout in (self.main, self.worktree):
            (checkout / "tools" / "playback_gateway.py").write_text((ROOT / "tools/playback_gateway.py").read_text())
        self.gateway = self.org / "playback-gateway"
        (self.gateway / ".git").mkdir(parents=True)

    def locator(self, checkout=None):
        return load("locator_" + str(id(checkout or self.worktree)), (checkout or self.worktree) / "tools/playback_gateway.py")

    def test_worktree_outside_the_org_finds_the_gateway_through_the_main_clone(self):
        self.assertEqual(self.gateway, self.locator().repository({}))

    def test_checkout_parents_come_before_the_main_clone(self):
        local = self.worktree.parent / "playback-gateway"
        (local / ".git").mkdir(parents=True)
        self.assertEqual(local, self.locator().repository({}))

    def test_environment_variable_takes_precedence(self):
        configured = self.base / "configured-gateway"
        configured.mkdir()
        self.assertEqual(configured, self.locator().repository({"VIPTV_PLAYBACK_GATEWAY": str(configured)}))

    def test_missing_clone_keeps_the_message(self):
        (self.gateway / ".git").rmdir()
        with self.assertRaises(SystemExit) as failure:
            self.locator().repository({})
        self.assertEqual("playback-gateway clone not found; set VIPTV_PLAYBACK_GATEWAY", str(failure.exception))

    def test_design_uses_the_same_rule(self):
        (self.org / "design" / ".git").mkdir(parents=True)
        for checkout in (self.main, self.worktree):
            (checkout / "tools" / "board_spec.py").write_text((ROOT / "tools/board_spec.py").read_text())
        sys.path.insert(0, str(self.worktree / "tools"))
        self.addCleanup(sys.path.remove, str(self.worktree / "tools"))
        previous = sys.modules.pop("playback_gateway", None)

        def restore():
            sys.modules.pop("playback_gateway", None)
            if previous is not None:
                sys.modules["playback_gateway"] = previous

        self.addCleanup(restore)
        board = load("board_spec_" + str(id(self.worktree)), self.worktree / "tools/board_spec.py")
        self.assertEqual(self.org / "design/viptv-design-system/reference/screens/html", board.ROOT)


if __name__ == "__main__":
    unittest.main()
