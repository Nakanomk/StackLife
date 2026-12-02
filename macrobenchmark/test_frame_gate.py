import sqlite3
import tempfile
from pathlib import Path
import unittest

from frame_gate import COMPONENT, PACKAGE, QUERY, evidence, parse_frames, score


class LayerGateTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.executescript("""
            CREATE TABLE process(upid INTEGER, name TEXT);
            CREATE TABLE actual_frame_timeline_slice(upid,layer_name,surface_frame_token,ts,dur,jank_type,present_type);
            CREATE TABLE expected_frame_timeline_slice(upid,layer_name,surface_frame_token,ts,dur);
        """)
        self.db.execute("INSERT INTO process VALUES(7,?)", (PACKAGE,))

    def frame(self, layer, expected, actual, jank="None"):
        # Two windows can legitimately have the same process and surface frame token.
        key = (7, f"TX - {COMPONENT}#{layer}", 99, 100)
        if expected is not None:
            self.db.execute("INSERT INTO expected_frame_timeline_slice VALUES(?,?,?,?,?)", (*key, expected))
        if actual is not None:
            self.db.execute("INSERT INTO actual_frame_timeline_slice VALUES(?,?,?,?,?,?,?)", (*key, actual, jank, "On-time Present"))

    def layers(self, roots):
        cursor = self.db.execute(QUERY)
        def rows():
            yield [col[0] for col in cursor.description]
            for row in cursor:
                yield list(map(str, row))
        return parse_frames("synthetic", rows(), roots)

    def test_shared_token_keeps_slow_modal_separate_from_main(self):
        self.frame(205, 20_000_000, 10_000_000)
        self.frame(10, 30_000_000, 55_000_000, "App Deadline Missed")
        samples = self.layers({"205"})  # The larger numerical ID is the main, by observed role.
        main = score([("trace", samples["main"])], "glass")
        modal = score([("trace", samples["modal"])], "glass")
        self.assertEqual((-10, True, 0), (main["p95Ms"], main["passed"], main["appMissedOrDropped"]))
        self.assertEqual((25, False, 1), (modal["p95Ms"], modal["passed"], modal["appMissedOrDropped"]))
        with self.assertRaisesRegex(ValueError, "ambiguous main"):
            self.layers(None)  # An assistant trace cannot silently masquerade as a single-window gate.

    def test_actual_cannot_borrow_expected_from_another_layer(self):
        self.frame(1, 20, 12)
        self.frame(2, None, 10)
        with self.assertRaisesRegex(ValueError, "actual=1, expected=0"):
            self.layers({"1"})

    def test_unpaired_or_duplicate_expected_is_not_ignored(self):
        self.frame(1, 20, None)
        with self.assertRaisesRegex(ValueError, "actual=0, expected=1"):
            self.layers(None)
        self.frame(1, 21, 16)
        with self.assertRaisesRegex(ValueError, "actual=1, expected=2"):
            self.layers(None)

    def test_absent_or_ambiguous_modal_cannot_be_scored(self):
        self.frame(1, 10, 9)
        with self.assertRaisesRegex(ValueError, "need one target process and layers"):
            self.layers({"1"})
        self.frame(2, 10, 9)
        self.frame(3, 10, 9)
        with self.assertRaisesRegex(ValueError, "ambiguous modal"):
            self.layers({"1"})

    def test_unattributable_expected_surface_invalidates_target(self):
        self.frame(1, 10, 9)
        self.db.execute("INSERT INTO expected_frame_timeline_slice VALUES(7,NULL,42,100,10)")
        with self.assertRaisesRegex(ValueError, "invalid frame row"):
            self.layers(None)


class EvidenceTest(unittest.TestCase):
    def test_incomplete_run_and_cross_scene_output_are_rejected(self):
        scene = "assistantPanelOpen"
        rows = []
        for mode, value in (("glass", "true"), ("solid", "false")):
            for i in range(5):
                rows.append(f"INSTRUMENTATION_STATUS: stacklife_layers={scene}:{mode}:{i}:10,17")
                rows.append(f"Traces: Iteration [{i}](file://AppearanceBenchmark_{scene}_glass_{value}__iter00{i}_2026-12-02-01-02-03.perfetto-trace)")
        with tempfile.TemporaryDirectory() as d:
            path = Path(d) / "runner"
            path.write_text("\n".join(rows), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "successful"):
                evidence(path, scene)
            rows.append("OK (2 tests)")
            path.write_text("\n".join(rows), encoding="utf-8")
            self.assertEqual(({"10", "17"}, "AppearanceBenchmark_assistantPanelOpen_glass_false__iter004_2026-12-02-01-02-03.perfetto-trace"),
                             evidence(path, scene)[("solid", 4)])
            rows[1] = rows[1].replace(scene, "assistantPanelClose")
            path.write_text("\n".join(rows), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "other benchmark scene"):
                evidence(path, scene)


if __name__ == "__main__":
    unittest.main()
