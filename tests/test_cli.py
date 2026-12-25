import json
import os
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from mindustry_devkit import cli
from mindustry_devkit.mlog_verify import mlog_cli_jar, verify_manifest_mlog


class TestCliAndMlog(unittest.TestCase):
    def test_init_project(self):
        with tempfile.TemporaryDirectory() as td:
            target = Path(td) / "DemoMap"
            rc = cli.main(["init", str(target), "--name", "DemoMap"])
            self.assertEqual(rc, 0)
            cfg = json.loads((target / "project.json").read_text(encoding="utf-8"))
            self.assertEqual(cfg["name"], "DemoMap")
            self.assertTrue((target / "README.md").exists())
            self.assertTrue((target / "AGENTS.md").exists())
            self.assertTrue((target / ".gitignore").exists())
            self.assertIn("DemoMap", (target / "README.md").read_text(encoding="utf-8"))
            self.assertFalse((target / "docs" / "README.md").read_text(encoding="utf-8").count("{{PROJECT_NAME}}"))
            readme = (target / "README.md").read_text(encoding="utf-8")
            self.assertIn("MlogCli", readme)
            self.assertIn("--declare vanilla", readme)

    def test_init_escapes_name_and_rejects_bad_targets(self):
        with tempfile.TemporaryDirectory() as td:
            target = Path(td) / "Quoted"
            rc = cli.main(["init", str(target), "--name", 'My "Map"'])
            self.assertEqual(rc, 0)
            cfg = json.loads((target / "project.json").read_text(encoding="utf-8"))
            self.assertEqual(cfg["name"], 'My "Map"')

            blocker = Path(td) / "plain-file.txt"
            blocker.write_text("x", encoding="utf-8")
            self.assertEqual(cli.main(["init", str(blocker)]), 2)

            bad = Path(td) / "BadName"
            self.assertEqual(cli.main(["init", str(bad), "--name", "bad\nname"]), 2)

    def test_worst_path_cli(self):
        with tempfile.TemporaryDirectory() as td:
            mask = Path(td) / "floor_mask.txt"
            mask.write_text("#####\n#####\n#####\n", encoding="utf-8")
            out = Path(td) / "wp.json"
            rc = cli.main(["worst-path", "--floor-mask", str(mask), "--out", str(out), "--angle-step", "30"])
            self.assertEqual(rc, 0)
            data = json.loads(out.read_text(encoding="utf-8"))
            self.assertTrue(data["pass"])
            self.assertLess(data["maxCellsPerRay"], 10)
            self.assertEqual(cli.main(["worst-path", "--floor-mask", str(mask), "--angle-step", "0"]), 2)
            self.assertEqual(cli.main(["worst-path", "--floor-mask", str(mask), "--rays-per-processor", "0"]), 2)

    def test_verify_manifest_empty_rejected(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            manifest = root / "m.json"
            manifest.write_text("{}", encoding="utf-8")
            self.assertEqual(cli.main(["verify-manifest", "--root", str(root), "--manifest", str(manifest)]), 1)
            self.assertEqual(cli.main(["verify-manifest", "--root", str(root), "--manifest", str(manifest),
                                       "--allow-empty"]), 0)

    def test_checksums_verify_does_not_create_dirs(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            (root / "a.txt").write_text("a", encoding="utf-8")
            self.assertEqual(cli.main(["checksums", "create", "--dir", str(root)]), 0)
            for name in ("logs", "raw", "audit", "montage"):
                p = root / name
                if p.exists():
                    p.rmdir()
            self.assertEqual(cli.main(["checksums", "verify", "--dir", str(root)]), 0)
            for name in ("logs", "raw", "audit", "montage"):
                self.assertFalse((root / name).exists(), name)

    def test_mlog_adapter_missing_files(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            (root / "bin").mkdir()
            (root / "lib").mkdir()
            (root / "bin" / "mlog.cmd").write_text("@echo off\n", encoding="utf-8")
            (root / "lib" / "MlogCli.jar").write_bytes(b"fake")
            game_jar = root / "game.jar"
            game_jar.write_bytes(b"fake-game")
            self.assertEqual(mlog_cli_jar(root / "bin" / "mlog.cmd").name, "MlogCli.jar")
            with self.assertRaises(FileNotFoundError):
                mlog_cli_jar(root / "missing.jar")
            manifest = root / "manifest.json"
            manifest.write_text(json.dumps({"vault": {"processors": [{"tag": "a", "x": 0, "y": 0}]}}), encoding="utf-8")
            rep = verify_manifest_mlog(manifest, root / "mlog", game_jar, root / "bin" / "mlog.cmd",
                                       root / "verify", root / "verify.json", workers=1)
            self.assertEqual(rep["summary"]["count"], 1)
            self.assertFalse(rep["summary"]["allOk"])
            self.assertTrue((root / "verify.json").exists())

    def test_mlog_adapter_rejects_bad_manifests(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            (root / "bin").mkdir()
            (root / "lib").mkdir()
            (root / "bin" / "mlog.cmd").write_text("@echo off\n", encoding="utf-8")
            (root / "lib" / "MlogCli.jar").write_bytes(b"fake")
            game_jar = root / "game.jar"
            game_jar.write_bytes(b"fake-game")
            manifest = root / "manifest.json"
            cases = [
                {"vault": {"processors": []}},
                {"vault": {"processors": [{"tag": "../evil", "x": 0, "y": 0}]}},
                {"vault": {"processors": [{"tag": "D:evil", "x": 0, "y": 0}]}},
                {"vault": {"processors": [{"tag": "C:evil", "x": 0, "y": 0}]}},
                {"vault": {"processors": [{"tag": "foo:bar", "x": 0, "y": 0}]}},
                {"vault": {"processors": [{"tag": "CON", "x": 0, "y": 0}]}},
                {"vault": {"processors": [{"tag": "nul.txt", "x": 0, "y": 0}]}},
                {"vault": {"processors": [{"tag": "trail.", "x": 0, "y": 0}]}},
                {"vault": {"processors": [{"tag": "bad\u0001name", "x": 0, "y": 0}]}},
                {"vault": {"processors": [{"tag": "a", "x": 0, "y": 0}, {"tag": "a", "x": 1, "y": 0}]}},
                {"vault": {"processors": [{"x": 0, "y": 0}]}},
            ]
            for data in cases:
                manifest.write_text(json.dumps(data), encoding="utf-8")
                with self.assertRaises(ValueError):
                    verify_manifest_mlog(manifest, root / "mlog", game_jar, root / "bin" / "mlog.cmd",
                                         root / "verify", root / "verify.json", workers=1)

    def test_verify_mlog_explains_missing_external_deps(self):
        keys = ("MINDUSTRY_JAR", "MINDUSTRY_GAME_JAR", "MLOG_CLI")
        old = {k: os.environ.get(k) for k in keys}
        try:
            for k in keys:
                os.environ.pop(k, None)
            with tempfile.TemporaryDirectory() as td:
                root = Path(td)
                (root / "manifest.json").write_text("{}", encoding="utf-8")
                (root / "project.json").write_text('{"name": "Demo"}', encoding="utf-8")
                rc = cli.main(["verify-mlog", "--project", str(root / "project.json"),
                               "--manifest", str(root / "manifest.json"), "--mlog-dir", str(root),
                               "--verify-dir", str(root / "verify"), "--report", str(root / "r.json")])
                self.assertEqual(rc, 2)
        finally:
            for k, v in old.items():
                if v is None:
                    os.environ.pop(k, None)
                else:
                    os.environ[k] = v


if __name__ == "__main__":
    unittest.main()
