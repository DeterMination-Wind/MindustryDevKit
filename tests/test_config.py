import os
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "src"))

from mindustry_devkit.config import ProjectConfig, load_jsonish


class TestConfig(unittest.TestCase):
    def test_load_jsonish_comments_and_trailing_commas(self):
        with tempfile.TemporaryDirectory() as td:
            p = Path(td) / "x.json"
            p.write_text('{\n // comment\n "a": 1, /* block */\n "b": [1, 2,],\n}\n', encoding="utf-8")
            self.assertEqual(load_jsonish(p), {"a": 1, "b": [1, 2]})

    def test_load_jsonish_preserves_urls_and_comment_like_strings(self):
        with tempfile.TemporaryDirectory() as td:
            p = Path(td) / "x.json"
            p.write_text('{"homepage": "https://example.com/x", "s": "a /* b */ c // d", "n": 1}',
                         encoding="utf-8")
            self.assertEqual(load_jsonish(p), {"homepage": "https://example.com/x",
                                               "s": "a /* b */ c // d", "n": 1})
            q = Path(td) / "hjsonish.json"
            q.write_text('{\n // c\n "url": "https://example.com/a",\n "s": "x // y,}",\n}\n',
                         encoding="utf-8")
            self.assertEqual(load_jsonish(q), {"url": "https://example.com/a", "s": "x // y,}"})

    def test_template_env_placeholders_resolve_or_none(self):
        keys = ("MINDUSTRY_JAR", "MINDUSTRY_GAME_JAR", "JAVA_HOME", "MLOG_CLI")
        old = {k: os.environ.get(k) for k in keys}
        try:
            with tempfile.TemporaryDirectory() as td:
                root = Path(td)
                template = (ROOT / "src" / "mindustry_devkit" / "templates" / "project" / "project.json").read_text(encoding="utf-8")
                cfg_path = root / "project.json"
                cfg_path.write_text(template.replace("{{PROJECT_NAME}}", "Demo"), encoding="utf-8")
                for k in keys:
                    os.environ.pop(k, None)
                cfg = ProjectConfig.load(cfg_path)
                self.assertEqual(cfg.name, "Demo")
                self.assertIsNone(cfg.game_jar)
                self.assertIsNone(cfg.java_home)
                self.assertIsNone(cfg.mlog_cli)

                os.environ["MINDUSTRY_JAR"] = str(root / "Mindustry.jar")
                os.environ["JAVA_HOME"] = str(root / "jdk")
                os.environ["MLOG_CLI"] = str(root / "MlogCli" / "bin" / "mlog.cmd")
                cfg = ProjectConfig.load(cfg_path)
                self.assertEqual(cfg.game_jar, root / "Mindustry.jar")
                self.assertEqual(cfg.java_home, str(root / "jdk"))
                self.assertEqual(cfg.mlog_cli, str(root / "MlogCli" / "bin" / "mlog.cmd"))
        finally:
            for k, v in old.items():
                if v is None:
                    os.environ.pop(k, None)
                else:
                    os.environ[k] = v

    def test_relative_paths_and_env_fallback(self):
        keys = ("MINDUSTRY_JAR", "MINDUSTRY_GAME_JAR")
        old = {k: os.environ.get(k) for k in keys}
        try:
            with tempfile.TemporaryDirectory() as td:
                root = Path(td)
                cfg_path = root / "project.json"
                cfg_path.write_text('{"name": "Demo", "gameJar": "vendor/Mindustry.jar", '
                                    '"mlogCli": "vendor/bin/mlog.cmd", "paths": {"map": "map/dist"}}',
                                    encoding="utf-8")
                cfg = ProjectConfig.load(cfg_path)
                self.assertEqual(cfg.game_jar, root / "vendor" / "Mindustry.jar")
                self.assertEqual(cfg.mlog_cli, str(root / "vendor" / "bin" / "mlog.cmd"))
                self.assertEqual(cfg.path("map"), root / "map" / "dist")

                os.environ.pop("MINDUSTRY_JAR", None)
                os.environ.pop("MINDUSTRY_GAME_JAR", None)
                cfg_path.write_text('{"name": "Demo"}', encoding="utf-8")
                cfg = ProjectConfig.load(cfg_path)
                self.assertIsNone(cfg.game_jar)

                os.environ["MINDUSTRY_JAR"] = str(root / "env-jar" / "Mindustry.jar")
                cfg = ProjectConfig.load(cfg_path)
                self.assertEqual(cfg.game_jar, root / "env-jar" / "Mindustry.jar")
        finally:
            for k, v in old.items():
                if v is None:
                    os.environ.pop(k, None)
                else:
                    os.environ[k] = v


if __name__ == "__main__":
    unittest.main()
