import json
import re
import tempfile
import unittest
from pathlib import Path
from uuid import uuid4

import replay_policy as policy
from replay_policy import replay, write_plot


class ReplayPolicyTests(unittest.TestCase):
    def setUp(self):
        self.session = str(uuid4())

    def batch(self, samples, baseline_rmssd=50, baseline_hr=60, baseline_skin=None):
        return {
            "session_id": self.session, "event_type": "telemetry_batch",
            "baseline_rmssd_ms": str(baseline_rmssd),
            "baseline_heart_rate_bpm": str(baseline_hr),
            "baseline_skin_temperature_c": "" if baseline_skin is None else str(baseline_skin),
            "samples_json": json.dumps(samples),
        }

    @staticmethod
    def sample(time, rmssd=50, hr=60, count=12, skin=None):
        return {"timestamp": time, "rmssd_ms": rmssd, "heart_rate_bpm": hr,
                "valid_ibi_sample_count": count, "skin_temperature_c": skin}

    def test_three_windows_required_for_mild_and_moderate(self):
        event = self.batch([
            self.sample(10_000, 39), self.sample(20_000, 39), self.sample(30_000, 39),
            self.sample(40_000, 29), self.sample(50_000, 29), self.sample(60_000, 29),
        ])
        rows = replay([event])
        self.assertEqual([row["replayed_level"] for row in rows],
                         ["NORMAL", "NORMAL", "MILD", "MILD", "MILD", "MODERATE"])

    def test_zero_rmssd_is_a_valid_relative_drop_after_positive_baseline(self):
        rows = replay([self.batch([
            self.sample(10_000, 0), self.sample(20_000, 0), self.sample(30_000, 0),
        ])])
        self.assertTrue(all(row["accepted"] for row in rows))
        self.assertEqual([row["replayed_level"] for row in rows],
                         ["NORMAL", "NORMAL", "MODERATE"])

    def test_missing_signal_breaks_escalation_and_never_counts_as_recovery(self):
        event = self.batch([
            self.sample(10_000, 39), self.sample(20_000, 39),
            self.sample(30_000, None, count=0),
            self.sample(40_000, 39), self.sample(50_000, 39), self.sample(60_000, 39),
            self.sample(70_000, 50, count=9),
        ])
        rows = replay([event])
        self.assertEqual(rows[5]["replayed_level"], "MILD")
        self.assertFalse(rows[6]["accepted"])
        self.assertEqual(rows[6]["replayed_level"], "MILD")

    def test_gap_and_temperature_only_candidate(self):
        event = self.batch([
            self.sample(10_000, skin=35), self.sample(20_000, skin=35),
            self.sample(50_000, skin=35), self.sample(60_000, skin=35),
            self.sample(70_000, skin=35),
        ], baseline_skin=33)
        rows = replay([event])
        self.assertEqual([row["replayed_level"] for row in rows],
                         ["NORMAL", "NORMAL", "NORMAL", "NORMAL", "MILD"])

    def test_three_normal_windows_deescalate(self):
        event = self.batch([
            self.sample(10_000, 39), self.sample(20_000, 39), self.sample(30_000, 39),
            self.sample(40_000), self.sample(50_000), self.sample(60_000),
        ])
        rows = replay([event])
        self.assertEqual([row["replayed_level"] for row in rows],
                         ["NORMAL", "NORMAL", "MILD", "MILD", "MILD", "NORMAL"])

    def test_plot_uses_only_real_exported_values(self):
        rows = replay([self.batch([self.sample(10_000), self.sample(20_000, 40)])])
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "trend.svg"
            write_plot(rows, [], path)
            output = path.read_text(encoding="utf-8")
            self.assertIn("<svg", output)
            self.assertIn("rmssd_ms", output)

    def test_missing_values_break_plot_line_and_empty_session_is_explicit(self):
        rows = replay([self.batch([
            self.sample(10_000), self.sample(20_000),
            self.sample(30_000, None, hr=None, count=0), self.sample(40_000),
        ])])
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "trend.svg"
            write_plot(rows, [], path)
            output = path.read_text(encoding="utf-8")
            self.assertEqual(output.count("<polyline"), 2)
            self.assertEqual(output.count("<circle"), 2)
            write_plot([], [], path)
            self.assertIn("No plottable", path.read_text(encoding="utf-8"))

    def test_replay_thresholds_match_watch_policy_defaults(self):
        watch_policy = (Path(__file__).resolve().parents[1] / "app" / "src" / "main"
                        / "java" / "com" / "example" / "rmssdwatch" / "health"
                        / "WarningPolicy.kt").read_text(encoding="utf-8")
        mappings = {
            "minimumValidIbiSamples": policy.MIN_VALID_IBI,
            "mildRmssdDropPercent": policy.MILD_RMSSD_DROP_PERCENT,
            "severeRmssdDropPercent": policy.SEVERE_RMSSD_DROP_PERCENT,
            "extremeRmssdDropPercent": policy.EXTREME_RMSSD_DROP_PERCENT,
            "elevatedHeartRatePercent": policy.ELEVATED_HEART_RATE_PERCENT,
            "extremeHeartRateRisePercent": policy.EXTREME_HEART_RATE_RISE_PERCENT,
            "mildSkinTemperatureDeltaC": policy.MILD_SKIN_TEMPERATURE_DELTA_C,
            "severeSkinTemperatureDeltaC": policy.SEVERE_SKIN_TEMPERATURE_DELTA_C,
            "extremeSkinTemperatureDeltaC": policy.EXTREME_SKIN_TEMPERATURE_DELTA_C,
            "mildPersistenceWindows": policy.PERSISTENCE_WINDOWS,
            "severePersistenceWindows": policy.PERSISTENCE_WINDOWS,
            "extremePersistenceWindows": policy.PERSISTENCE_WINDOWS,
            "deescalationPersistenceWindows": policy.PERSISTENCE_WINDOWS,
        }
        for kotlin_field, replay_value in mappings.items():
            with self.subTest(field=kotlin_field):
                match = re.search(rf"\bval {kotlin_field}:\s*\w+\s*=\s*([0-9_.]+)", watch_policy)
                self.assertIsNotNone(match)
                self.assertEqual(float(match.group(1).replace("_", "")), float(replay_value))


if __name__ == "__main__":
    unittest.main()
