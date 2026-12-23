"""Checks the licence generator's failure and dedup rules on small fixtures."""
import json
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import generate_licences as generator


class LicencesTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.root = Path(self.temporary.name)
        self.addCleanup(self.temporary.cleanup)
        self.patch = mock.patch.multiple(generator, ROOT=self.root, EXTRA_INDEX=self.root / "licenses/extra/index.json")
        self.patch.start()
        self.addCleanup(self.patch.stop)
        self.cache = self.root / "caches/modules-2/files-2.1"

    def artifact(self, name, licence_text=None, version="1.0", group="example"):
        directory = self.cache / group / name / version / "hash"
        directory.mkdir(parents=True)
        path = directory / f"{name}-{version}.jar"
        with zipfile.ZipFile(path, "w") as archive:
            archive.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n")
            if licence_text is not None:
                archive.writestr("META-INF/LICENSE.txt", licence_text)
        return path

    def added_entry(self, name, text, licence="MIT License"):
        text_path = self.root / "licenses/extra/texts" / f"{name}.txt"
        text_path.parent.mkdir(parents=True)
        text_path.write_text(text, encoding="utf-8")
        self.root.joinpath("licenses/extra").mkdir(parents=True, exist_ok=True)
        generator.EXTRA_INDEX.write_text(json.dumps({"entries": [{
            "id": f"maven:example:{name}", "ecosystem": "maven", "name": f"example:{name}",
            "licence": licence, "texts": [str(text_path.relative_to(self.root))],
        }]}), encoding="utf-8")

    def test_notice_file_is_used_when_a_package_has_no_licence_file(self):
        package = self.root / "package"
        package.mkdir(parents=True)
        (package / "NOTICE.txt").write_text("Notice text for a package without a licence file.\n", encoding="utf-8")
        (package / "README.md").write_text("readme\n", encoding="utf-8")
        self.assertEqual([package / "NOTICE.txt"], generator.licence_file_names(package))

    def test_missing_text_names_the_library(self):
        path = self.artifact("no-licence")
        missing, resolved = [], []
        rows = generator.maven_rows([str(path)], "android", generator.ExtraStore(), generator.TextStore(), missing, resolved)
        self.assertEqual([], rows)
        self.assertTrue(any("example:no-licence" in item for item in missing), missing)
        self.assertEqual("example:no-licence", resolved[0]["name"])

    def test_added_text_is_used_and_identical_texts_are_stored_once(self):
        text = "MIT License\n\nPermission is hereby granted, free of charge, to any person obtaining a copy.\n"
        self.added_entry("one", text)
        generator.EXTRA_INDEX.write_text(json.dumps({"entries": [{
            "id": "maven:example:one", "ecosystem": "maven", "name": "example:one", "licence": "MIT License",
            "texts": ["licenses/extra/texts/one.txt"],
        }, {
            "id": "maven:example:two", "ecosystem": "maven", "name": "example:two", "licence": "MIT License",
            "texts": ["licenses/extra/texts/one.txt"],
        }]}), encoding="utf-8")
        extras = generator.ExtraStore()
        store = generator.TextStore()
        missing, resolved = [], []
        rows = generator.maven_rows([str(self.artifact("one")), str(self.artifact("two"))], "android", extras, store, missing, resolved)
        self.assertEqual([], missing)
        self.assertEqual(2, len(rows))
        self.assertEqual(1, len({row["texts"][0] for row in rows}))
        self.assertEqual(1, len(store.texts))
        self.assertEqual({"maven:example:one", "maven:example:two"}, extras.used)

    def test_unused_added_text_fails_and_a_used_one_passes(self):
        self.added_entry("used", "MIT License\n\nPermission is hereby granted, free of charge.\n")
        reports = self.root / "reports/android"
        reports.mkdir(parents=True)
        report = reports / "report.json"
        report.write_text(json.dumps({"platform": "android", "usedExtra": [], "rows": []}), encoding="utf-8")
        marker = self.root / "marker"
        with self.assertRaises(SystemExit) as failure:
            generator.check_reports(self.root / "reports", marker, validate=False)
        self.assertIn("maven:example:used", str(failure.exception))
        report.write_text(json.dumps({"platform": "android", "usedExtra": ["maven:example:used"], "rows": []}), encoding="utf-8")
        generator.check_reports(self.root / "reports", marker, validate=False)
        self.assertTrue(marker.is_file())

    def test_spdx_expressions_map_to_display_names_without_repeats(self):
        self.assertEqual("Apache License 2.0", generator.display_licence("The Apache Software License, Version 2.0"))
        self.assertEqual("MIT License or Apache License 2.0", generator.display_licence("MIT OR Apache-2.0"))
        self.assertEqual("Apache License 2.0 or MIT License", generator.display_licence("Apache-2.0 OR Apache-2.0 OR MIT"))
        self.assertEqual("BSD 3-Clause License", generator.display_licence("BSD-3-Clause"))
        self.assertEqual("", generator.classify_licence("not a licence"))
        self.assertEqual("ISC License", generator.classify_licence(
            "Permission to use, copy, modify, and distribute this software for any purpose with or without fee is hereby granted."))

    def test_variant_artifacts_share_one_library(self):
        self.assertEqual("lifecycle-runtime-compose", generator.logical_artifact("lifecycle-runtime-compose-iossimulatorarm64"))
        self.assertEqual("components-resources", generator.logical_artifact("components-resources-iosSimulatorArm64"))
        self.assertEqual("coil", generator.logical_artifact("coil"))

    def test_go_list_keeps_module_paths_and_drops_stdlib_packages(self):
        fake = self.root / "fake-go"
        fake.write_text(
            "#!/usr/bin/env python3\n"
            "import json,sys\n"
            "if sys.argv[1:3] == ['list','-deps']:\n"
            "    print(json.dumps({'ImportPath':'fmt'}))\n"
            "    print(json.dumps({'ImportPath':'example/module/pkg','Module':{'Path':'example/module','Version':'v1.2.3','Dir':'/tmp'}}))\n"
            "    print(json.dumps({'ImportPath':'example/module/replaced','Module':{'Path':'github.com/anacrolix/torrent','Version':'v1.0.0','Dir':'/tmp/x','Replace':{'Path':'./third_party/torrent','Dir':'/tmp/torrent'}}}))\n",
            encoding="utf-8")
        fake.chmod(0o755)
        modules = generator.go_list_modules(self.root, "torrent-worker", "linux", "amd64", {"GO": str(fake)})
        self.assertEqual({("example/module", "v1.2.3"), ("github.com/anacrolix/torrent", "v1.0.0")}, set(modules))
        self.assertEqual("/tmp/torrent", modules[("github.com/anacrolix/torrent", "v1.0.0")]["Dir"])


if __name__ == "__main__":
    unittest.main()
