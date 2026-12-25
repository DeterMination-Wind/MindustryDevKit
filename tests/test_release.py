import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from mindustry_devkit.evidence import EvidenceWorkspace, sha256_file
from mindustry_devkit.release import (pin_artifact, stage_screenshots, verify_manifest_references,
                                      verify_release, write_manifest)


class TestRelease(unittest.TestCase):
    def test_pin_stage_and_verify_manifest(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            cand = root / "logic" / "dist" / "candidate.msav"
            cand.parent.mkdir(parents=True)
            cand.write_bytes(b"fake-msav-bytes")
            rel = root / "release"
            pin = pin_artifact(cand, rel / "map.msav", rel / "map.msav.sha256")
            self.assertEqual(pin["sha256"], sha256_file(cand))
            self.assertEqual((rel / "map.msav.sha256").read_text(encoding="utf-8").strip().split()[0], pin["sha256"])

            try:
                from PIL import Image
            except Exception as e:
                self.skipTest(f"Pillow not available: {e}")
            src = root / "raw" / "shot.png"
            src.parent.mkdir(parents=True)
            Image.new("RGB", (32, 20), (30, 60, 90)).save(src)
            files = stage_screenshots([("01_shot.png", src, "raw_capture", "demo shot")],
                                      rel / "screenshots", root=root, index_path=rel / "screenshots" / "README.md")
            self.assertEqual(len(files), 1)
            self.assertTrue(files[0]["byte_identical_to_source"])
            self.assertEqual(files[0]["path"], files[0]["release_path"])
            idx = rel / "screenshots" / "README.md"
            self.assertIn("demo shot", idx.read_text(encoding="utf-8"))

            ws = EvidenceWorkspace(root, "evidence")
            ws.write_results({"schema": "demo", "allPass": True})
            ws.write_checksums()

            manifest = {
                "schema": "demo.release/1",
                "artifact": {"path": "release/map.msav", "bytes": pin["bytes"], "sha256": pin["sha256"]},
                "index": {"path": str(idx.relative_to(root)).replace("\\", "/"), "bytes": idx.stat().st_size,
                          "sha256": sha256_file(idx)},
                "screenshots": files,
            }
            mp = rel / "manifest.json"
            write_manifest(mp, manifest)
            v = verify_manifest_references(root, manifest)
            self.assertTrue(v["ok"], v)
            self.assertEqual(v["checked"], 3)  # artifact + index + screenshot
            r = verify_release(root, mp, root / "evidence" / "checksums.sha256")
            self.assertTrue(r["ok"], r)

            # tamper screenshot -> manifest verification must catch it
            (rel / "screenshots" / "01_shot.png").write_bytes(b"tampered")
            v3 = verify_manifest_references(root, manifest)
            self.assertFalse(v3["ok"])
            self.assertTrue(any(i.get("error") == "sha256" for i in v3["issues"]))

            # tamper artifact -> manifest verification must catch it
            (rel / "map.msav").write_bytes(b"tampered")
            v2 = verify_manifest_references(root, manifest)
            self.assertFalse(v2["ok"])
            self.assertTrue(any(i["error"] == "sha256" for i in v2["issues"]))

    def test_manifest_rejects_path_escape_and_empty(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td) / "project"
            root.mkdir()
            outside = Path(td) / "outside.txt"
            outside.write_text("outside", encoding="utf-8")
            rel_payload = {"bytes": outside.stat().st_size, "sha256": sha256_file(outside)}
            for ref in ({"path": "../outside.txt", **rel_payload},
                        {"path": str(outside), **rel_payload}):
                res = verify_manifest_references(root, ref)
                self.assertFalse(res["ok"], ref)
                self.assertTrue(any(i.get("error") == "outside_root" for i in res["issues"]), res)
            empty = verify_manifest_references(root, {})
            self.assertFalse(empty["ok"])
            self.assertTrue(any(i.get("error") == "empty" for i in empty["issues"]))
            self.assertTrue(verify_manifest_references(root, {}, allow_empty=True)["ok"])

            # malformed bytes field returns structured issue
            inside = root / "a.txt"
            inside.write_text("abc", encoding="utf-8")
            bad = verify_manifest_references(root, {"path": "a.txt", "bytes": "not-int"})
            self.assertFalse(bad["ok"])
            self.assertTrue(any(i.get("error") == "invalid_bytes" for i in bad["issues"]), bad)

            # malformed non-string path must not be silently skipped even alongside valid refs
            valid = {"path": "a.txt", "bytes": inside.stat().st_size, "sha256": sha256_file(inside)}
            for bad_path in (123, None, "", ["a.txt"]):
                mixed = {"good": valid, "broken": {"path": bad_path, "bytes": 1, "sha256": "x"}}
                res = verify_manifest_references(root, mixed)
                self.assertFalse(res["ok"], res)
                self.assertEqual(res["checked"], 2)
                self.assertTrue(any(i.get("error") == "invalid_path" for i in res["issues"]), res)

            # legacy release_path alias is still validated
            legacy = {"release_path": "a.txt", "bytes": inside.stat().st_size, "sha256": sha256_file(inside)}
            self.assertTrue(verify_manifest_references(root, {"files": [legacy]})["ok"])
            legacy["sha256"] = "0" * 64
            self.assertFalse(verify_manifest_references(root, {"files": [legacy]})["ok"])

    def test_stage_screenshots_guards_sources(self):
        try:
            from PIL import Image
        except Exception as e:
            self.skipTest(f"Pillow not available: {e}")
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            raw = root / "raw"
            raw.mkdir()
            src = raw / "shot.png"
            Image.new("RGB", (8, 8), (1, 2, 3)).save(src)
            with self.assertRaises(ValueError):
                stage_screenshots([("../escape.png", src, "raw", "bad")], root / "out", root=root)
            with self.assertRaises(ValueError):
                stage_screenshots([("shot.png", src, "raw", "self")], raw, root=root, remove_existing_png=True)
            self.assertTrue(src.exists())
            files = stage_screenshots([("copy.png", src, "raw", "copy")], root / "out", root=root)
            self.assertTrue(src.exists())
            self.assertEqual(files[0]["source_path"], "raw/shot.png")


if __name__ == "__main__":
    unittest.main()
