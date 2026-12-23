"""Locate a sibling org checkout: its VIPTV_* variable, a directory next to or
above this checkout, or next to or above the main clone a worktree belongs to."""
from pathlib import Path
import os
import subprocess

root = Path(__file__).resolve().parents[1]


def main_clone_parents(checkout):
    try:
        common = subprocess.check_output(
            ["git", "-C", str(checkout), "rev-parse", "--path-format=absolute", "--git-common-dir"],
            text=True, stderr=subprocess.DEVNULL,
        ).strip()
    except (OSError, subprocess.CalledProcessError):
        return []
    return list(Path(common).resolve().parent.parents)


def sibling(name, variable, env=os.environ, checkout=root):
    configured = env.get(variable)
    if configured:
        return Path(configured)
    for parents in (checkout.parents, main_clone_parents(checkout)):
        for parent in parents:
            candidate = parent / name
            if (candidate / ".git").exists():
                return candidate
    raise SystemExit(f"{name} clone not found; set {variable}")


def repository(env=os.environ):
    return sibling("playback-gateway", "VIPTV_PLAYBACK_GATEWAY", env)


if __name__ == "__main__":
    print(repository())
