import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from mindustry_devkit import harness


class TestHarness(unittest.TestCase):
    def test_scenario_tsv(self):
        text = harness.scenario_tsv([{"name": "p1", "team": 1, "xA": 2, "yA": 3, "rotA": 0},
                                     {"name": "p2", "team": 2}])
        lines = [l for l in text.splitlines() if l and not l.startswith("#")]
        self.assertEqual(lines[0].split(), ["p1", "1", "2", "3", "0", "2", "3", "0"])
        with self.assertRaises(ValueError):
            harness.scenario_tsv([{"name": "bad name", "team": 1}])

    def test_launch_failure_closes_log_and_raises(self):
        with tempfile.TemporaryDirectory() as td:
            missing = Path(td) / "does-not-exist-xyz"
            log = Path(td) / "run.log"
            with self.assertRaises(OSError):
                harness.launch("bad", [str(missing)], log)
            self.assertTrue(log.exists())


if __name__ == "__main__":
    unittest.main()
