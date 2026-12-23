"""Copy the licence texts of the Go modules linked into a torrent worker."""
from pathlib import Path
import shutil

from generate_licences import ExtraStore, decode_text, go_list_modules, licence_file_names, read_path_texts


def copy_linked_module_licences(env: dict, source: Path, commands: list[tuple[str, str, str]], destination: Path,
                                ecosystem_extra: ExtraStore | None = None) -> dict[tuple[str, str], dict]:
    modules: dict[tuple[str, str], dict] = {}
    for command, goos, goarch in commands:
        modules.update(go_list_modules(source, command, goos, goarch, env))
    extras = ecosystem_extra or ExtraStore()
    destination.mkdir(parents=True, exist_ok=True)
    for (path, version), module in sorted(modules.items()):
        directory = Path(module.get("Dir", "")) if module.get("Dir") else None
        files: list[tuple[str, bytes]] = []
        if directory and directory.is_dir():
            for license_path in licence_file_names(directory):
                try:
                    data = license_path.read_bytes()
                except OSError:
                    continue
                if len(data.strip()) >= 40:
                    files.append((license_path.name, data))
        if not files:
            entry = extras.lookup("go", path, None)
            if entry is None:
                raise SystemExit(f"Go module {path} {version} has no licence text; add one under licenses/extra/")
            texts = extras.texts(entry)
            for index, data in enumerate(texts):
                files.append((f"LICENSE-{index}" if len(texts) > 1 else "LICENSE", data))
        target = destination / path
        target.mkdir(parents=True, exist_ok=True)
        for name, data in files:
            (target / name).write_bytes(data)
    return modules
