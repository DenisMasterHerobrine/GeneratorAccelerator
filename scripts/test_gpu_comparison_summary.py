"""Offline regression checks for measurement direction and backend stage aliases."""
import unittest
from summarize_gpu_comparison import delta_percent, stage_name, summarize_throughput


class SummaryTest(unittest.TestCase):
    def test_slowdown_is_positive(self):
        self.assertEqual(25, delta_percent(4, 5))
        self.assertEqual(-25, delta_percent(4, 3))
        with self.assertRaises(ValueError):
            delta_percent(0, 1)

    def test_stage_alias_keeps_surface_distinct(self):
        self.assertEqual("corner32", stage_name("corner32pc"))
        self.assertEqual("corner32", stage_name("corner32JavaToGpu"))
        self.assertNotEqual(stage_name("surfaceJavaToGpu"), stage_name("surface.build"))

    def test_pairing_and_units(self):
        samples = [dict(backend=b, round=r, chunks=2, requestNs=ns, applyNs=2000,
                        kernelUsPerChunk={"corner32pc" if b == "manual" else "corner32": ns/1000})
                   for r in range(3) for b, ns in [("manual", 8000), ("javatogpu", 10000)]]
        row = summarize_throughput([dict(samples=samples)])
        self.assertEqual(4, row["manualUs"])
        self.assertEqual(5, row["javaUs"])
        self.assertEqual(25, row["pairedMedianPercent"])
        self.assertEqual(1, row["manualApplyUs"])
        self.assertEqual(1, len(row["stages"]))
        with self.assertRaises(ValueError):
            summarize_throughput([dict(samples=samples[:-1])])
        with self.assertRaises(ValueError):
            summarize_throughput([dict(samples=samples, side=12), dict(samples=samples, side=32)])


if __name__ == "__main__":
    unittest.main()
