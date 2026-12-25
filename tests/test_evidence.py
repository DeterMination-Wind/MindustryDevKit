import json
import os
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from mindustry_devkit.evidence import EvidenceWorkspace, find_java, free_port, java_cmd, run_cmd, sha256_file


class TestEvidence(unittest.TestCase):
    def test_workspace_run_results_checksums(self):
        with tempfile.TemporaryDirectory() as td:
            ws = EvidenceWorkspace(Path(td), "evidence")
            rc, out = ws.run([sys.executable, "-c", "print('hello evidence')"], log_name="hello.log", timeout=30)
            self.assertEqual(rc, 0)
            self.assertIn("hello evidence", out)
            self.assertTrue((ws.logs / "hello.log").exists())
            self.assertTrue(ws.commands)
            ws.write_results({"schema": "demo", "allPass": True})
            self.assertTrue((ws.evidence_dir / "results.json").exists())
            self.assertIn("hello evidence", (ws.evidence_dir / "commands.txt").read_text(encoding="utf-8"))
            lines = ws.write_checksums()
            self.assertTrue(any(l.endswith("results.json") for l in lines))
            v = ws.verify_checksums()
            self.assertTrue(v["ok"], v)
            # corrupt one file and verify failure is reported
            (ws.logs / "hello.log").write_text("tampered", encoding="utf-8")
            v2 = ws.verify_checksums()
            self.assertFalse(v2["ok"])
            self.assertIn("logs/hello.log", v2["bad"])

            # malformed and escaping lines must return structured failure, not crash
            ck = ws.evidence_dir / "checksums.sha256"
            ck.write_text("not-a-valid-line\n" + "0" * 64 + "  ../outside.txt\n", encoding="utf-8")
            v3 = ws.verify_checksums()
            self.assertFalse(v3["ok"])
            errors = {i.get("error") for i in v3["issues"]}
            self.assertIn("malformed", errors)
            self.assertIn("outside_root", errors)

    def test_helpers(self):
        self.assertGreater(free_port(), 0)
        with tempfile.TemporaryDirectory() as td:
            fake_bin = Path(td) / "bin"
            fake_bin.mkdir()
            fake_java = fake_bin / ("java.exe" if os.name == "nt" else "java")
            fake_java.write_text("stub", encoding="utf-8")
            self.assertEqual(Path(find_java(td)), fake_java)
        self.assertTrue(find_java().endswith(("java.exe", "java")))
        cmd = java_cmd("Main", ["a", "b"], ["--x", "1"], xmx="256m", java="javac")
        self.assertIn("-Xmx256m", cmd)
        self.assertEqual(cmd[cmd.index("-cp") + 1], os.pathsep.join(["a", "b"]))
        self.assertEqual(cmd[-3:], ["Main", "--x", "1"])
        rc, out = run_cmd([sys.executable, "-c", "print('ok')"], timeout=20)
        self.assertEqual(rc, 0)
        self.assertIn("ok", out)


if __name__ == "__main__":
    unittest.main()
