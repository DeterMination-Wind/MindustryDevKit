import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


class TestPackaging(unittest.TestCase):
    def test_wheel_contains_templates_and_installed_init_works(self):
        try:
            import setuptools  # noqa: F401
        except Exception as e:
            self.skipTest(f"setuptools not available: {e}")
        with tempfile.TemporaryDirectory() as td:
            t = Path(td)
            pkg = t / "pkg"
            shutil.copytree(ROOT, pkg, ignore=shutil.ignore_patterns(
                ".git", "__pycache__", "build", "dist", "*.egg-info", "java"))
            wh = t / "wheelhouse"
            wh.mkdir()
            r = subprocess.run(
                [sys.executable, "-m", "pip", "wheel", "--no-deps", "--no-build-isolation",
                 "-w", str(wh), str(pkg)],
                capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=180)
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            wheels = list(wh.glob("*.whl"))
            self.assertEqual(len(wheels), 1, wheels)
            with zipfile.ZipFile(wheels[0]) as z:
                names = z.namelist()
            self.assertTrue(any(n.endswith("mindustry_devkit/templates/project/project.json") for n in names))
            self.assertTrue(any(n.endswith("mindustry_devkit/templates/project/.gitignore") for n in names))
            self.assertTrue(any(n.endswith("mindustry_devkit/templates/project/scripts/build-java.ps1") for n in names))

            site = t / "site"
            r = subprocess.run([sys.executable, "-m", "pip", "install", "--no-deps", "--target", str(site),
                                str(wheels[0])], capture_output=True, text=True, encoding="utf-8",
                               errors="replace", timeout=180)
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            env = os.environ.copy()
            env["PYTHONPATH"] = str(site)
            env["PYTHONDONTWRITEBYTECODE"] = "1"
            out = t / "InstalledMap"
            r = subprocess.run([sys.executable, "-m", "mindustry_devkit", "init", str(out), "--name", "InstalledMap"],
                               cwd=str(t), env=env, capture_output=True, text=True, encoding="utf-8",
                               errors="replace", timeout=60)
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            cfg = json.loads((out / "project.json").read_text(encoding="utf-8"))
            self.assertEqual(cfg["name"], "InstalledMap")
            self.assertTrue((out / "docs" / "ACCEPTANCE.md").exists())
            self.assertTrue((out / "scripts" / "build-java.ps1").exists())


if __name__ == "__main__":
    unittest.main()
