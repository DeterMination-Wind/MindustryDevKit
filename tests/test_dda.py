import math
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from mindustry_devkit import dda
from mindustry_devkit.worst_path import WorstPathOptions, analyze_floor_mask


class TestDDA(unittest.TestCase):
    def setUp(self):
        # 7x5 all open except a single blocked tile at (3,2)
        self.mask = [
            "#######",
            "#######",
            "###.###",
            "#######",
            "#######",
        ]

    def test_cardinal_ray_hits_map_edge(self):
        r = dda.dda_ray(self.mask, 2.0, 1.0, 1.0, 0.0, cfg=dda.DDARaycastConfig(light_radius_tiles=0.0))
        self.assertTrue(r["hit"])
        self.assertAlmostEqual(r["x"], 6.5, places=6)  # last open tile 6 boundary with out-of-bounds tile 7
        self.assertAlmostEqual(r["y"], 1.0, places=6)
        self.assertEqual(r["cells"], 5)

    def test_ray_hits_single_wall(self):
        r = dda.dda_ray(self.mask, 1.0, 2.0, 1.0, 0.0, cfg=dda.DDARaycastConfig(light_radius_tiles=0.0))
        self.assertTrue(r["hit"])
        self.assertAlmostEqual(r["x"], 2.5, places=6)  # left face of tile (3,2)
        self.assertAlmostEqual(r["y"], 2.0, places=6)

    def test_corner_is_not_skipped(self):
        # Diagonal ray at 45 degrees grazes the corner of blocked tile (2,2) from (1,3)? Use larger grid below.
        mask = ["#####", "#####", "##.##", "#####", "#####"]
        # from (1,3) toward +x,-y (45 deg): corner at (1.5,2.5) enters tile (2,2) blocked on next step
        s = math.sqrt(0.5)
        r = dda.dda_ray(mask, 1.0, 3.0, s, -s, cfg=dda.DDARaycastConfig(light_radius_tiles=0.0))
        self.assertTrue(r["hit"])
        self.assertLess(r["x"], 2.5)
        self.assertLess(r["y"], 3.0)

    def test_finite_range_clamps_hit(self):
        cfg = dda.DDARaycastConfig(range_tiles=1.0, light_radius_tiles=0.0)
        r = dda.dda_ray(self.mask, 2.0, 1.0, 1.0, 0.0, cfg=cfg)
        self.assertAlmostEqual(r["x"], 3.0, places=6)
        self.assertAlmostEqual(r["y"], 1.0, places=6)

    def test_light_hole_pushes_near_vertex(self):
        cfg = dda.DDARaycastConfig(light_radius_tiles=2.0)
        r = dda.dda_ray(self.mask, 1.0, 2.0, 1.0, 0.0, cfg=cfg)
        self.assertAlmostEqual(r["x"], 3.0, places=6)  # wall at 2.5 pushed out to radius 2.0
        self.assertAlmostEqual(r["y"], 2.0, places=6)

    def test_oracle_and_visible_mask(self):
        try:
            import numpy  # noqa: F401
        except Exception as e:
            self.skipTest(f"numpy not available: {e}")
        cfg = dda.DDARaycastConfig(fov_deg=100.0, intervals=24, light_radius_tiles=1.0)
        rays = dda.oracle_rays(self.mask, 1.0, 2.0, 0.0, cfg)
        self.assertEqual(rays["near"].shape, (25, 2))
        self.assertGreaterEqual(rays["blocked"], 1)
        vis = dda.visible_mask(160, 120, 8.0, 16.0, 3.0, 1.0, 2.0, 0.0, rays["near"], cfg)
        self.assertEqual(vis.shape, (120, 160))
        self.assertTrue(vis[60, 80])  # center is inside the light hole / cone

    def test_truncated_ray_reports_endpoint(self):
        mask = ["#" * 30]
        cfg = dda.DDARaycastConfig(max_cells=3, light_radius_tiles=0.0)
        r = dda.dda_ray(mask, 10.0, 0.0, 1.0, 0.0, cfg=cfg)
        self.assertFalse(r["hit"])
        self.assertTrue(r["truncated"])
        self.assertEqual(r["cells"], 3)
        self.assertAlmostEqual(r["x"], 13.5, places=6)

    def test_invalid_config_and_sweep_args(self):
        with self.assertRaises(ValueError):
            dda.DDARaycastConfig(intervals=0)
        with self.assertRaises(ValueError):
            dda.DDARaycastConfig(max_cells=0)
        with self.assertRaises(ValueError):
            dda.worst_cells_sweep(self.mask, angle_step_deg=0)
        with self.assertRaises(ValueError):
            analyze_floor_mask(self.mask, WorstPathOptions(angle_step_deg=0))
        with self.assertRaises(ValueError):
            analyze_floor_mask(self.mask, WorstPathOptions(rays_per_processor=-1))

    def test_worst_path_bound(self):
        res = analyze_floor_mask(self.mask, WorstPathOptions(frame_budget=1000, angle_step_deg=15.0))
        self.assertLess(res["maxCellsPerRay"], 20)
        self.assertLess(res["executedInstructionsPerProcessorBound"], 1000)
        self.assertTrue(res["pass"])
        self.assertIn("marginInstr", res)
        self.assertIn("rawMarginInstr", res)


if __name__ == "__main__":
    unittest.main()
