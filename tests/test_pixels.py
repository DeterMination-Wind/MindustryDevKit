import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from mindustry_devkit import pixels


class TestPixels(unittest.TestCase):
    def test_strip_tags_and_projection(self):
        self.assertEqual(pixels.strip_color_tags("[orange]DAGGER ARENA[]"), "DAGGER ARENA")
        x, y = pixels.world_to_screen(160.0, 564.0, 160.0, 564.0, 3.0, 1280, 720)
        self.assertAlmostEqual(x, 640.0)
        self.assertAlmostEqual(y, 360.0)
        wx, wy = pixels.screen_to_world(x, y, 160.0, 564.0, 3.0, 1280, 720)
        self.assertAlmostEqual(wx, 160.0)
        self.assertAlmostEqual(wy, 564.0)

    def test_image_helpers_and_montage(self):
        try:
            from PIL import Image, ImageDraw
            import numpy as np
        except Exception as e:
            self.skipTest(f"Pillow/numpy not available: {e}")
        with tempfile.TemporaryDirectory() as td:
            d = Path(td)
            for i, color in enumerate([(200, 50, 50), (50, 200, 50)]):
                im = Image.new("RGB", (160, 90), color)
                ImageDraw.Draw(im).rectangle([10, 10, 50, 40], fill=(0, 0, 0))
                im.save(d / f"img{i}.png")
            stats = pixels.image_stats(d / "img0.png")
            self.assertEqual(stats["width"], 160)
            self.assertGreater(stats["meanMaxChannel"], 0)
            out = pixels.make_contact_sheet(d / "sheet.png", "demo", [(d / "img0.png", "red"), (d / "img1.png", "green")], cols=2, cell_w=160)
            self.assertTrue(out and out.exists())
            self.assertGreater(pixels.image_stats(out)["width"], 300)
            crop = d / "crop.png"
            pixels.crop_image(d / "img0.png", crop, box=(0, 0, 80, 45), resize=(160, 90))
            self.assertEqual(pixels.image_stats(crop)["width"], 160)
            mask = np.zeros((20, 20), dtype=bool)
            mask[2:5, 2:5] = True
            mask[10:12, 10:12] = True
            n, largest, bbox = pixels.connected_components(mask)
            self.assertEqual(n, 2)
            self.assertEqual(largest, 9)
            self.assertEqual(bbox, [2, 2, 4, 4])
            dil = pixels.dilate_mask(mask, 1)
            self.assertGreater(int(dil.sum()), int(mask.sum()))
            der = pixels.erode_mask(dil, 1)
            self.assertGreaterEqual(int(der.sum()), int(mask.sum()))
            dbg = pixels.save_mask_debug(d / "img0.png", np.ones((90, 160), dtype=bool), d / "dbg.png")
            self.assertTrue(dbg.exists())

    def test_numpy_fallback_without_scipy(self):
        try:
            import numpy as np
        except Exception as e:
            self.skipTest(f"numpy not available: {e}")
        mask = np.zeros((20, 20), dtype=bool)
        mask[2:4, 2:4] = True
        mask[10:12, 10:12] = True
        old = pixels.ndi
        pixels.ndi = None
        try:
            n, largest, bbox = pixels.connected_components(mask)
            self.assertEqual((n, largest, bbox), (2, 4, [2, 2, 3, 3]))
            dil = pixels.dilate_mask(mask, 1)
            self.assertGreater(int(dil.sum()), int(mask.sum()))
            er = pixels.erode_mask(mask, 1)
            self.assertLess(int(er.sum()), int(mask.sum()))
            empty = np.zeros((4, 4), dtype=bool)
            self.assertEqual(pixels.connected_components(empty), (0, 0, [0, 0, 0, 0]))
        finally:
            pixels.ndi = old


if __name__ == "__main__":
    unittest.main()
