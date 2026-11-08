import unittest
import csv
import json
import tempfile
from pathlib import Path

from warning_backend import DemoThresholds, EventLogger, FeedbackLogger, WarningStateMachine
from uuid import uuid4


class WarningStateMachineTests(unittest.TestCase):
    def test_default_baseline_requires_thirty_samples(self):
        machine = WarningStateMachine()
        self.assertEqual(machine.start_baseline_calibration()["samples_required"], 30)
        for timestamp in range(1, 30):
            result = machine.evaluate({"timestamp": timestamp, "rmssd_ms": 50, "heart_rate_bpm": 70})
            self.assertEqual(result["status"], "calibrating")
        result = machine.evaluate({"timestamp": 30, "rmssd_ms": 50, "heart_rate_bpm": 70})
        self.assertEqual(result["status"], "baseline_ready")
        self.assertEqual(result["samples_collected"], 30)

    def setUp(self):
        self.machine = WarningStateMachine(
            DemoThresholds(
                mild_persistence_samples=2,
                severe_persistence_samples=2,
                resting_baseline_samples=3,
            )
        )
        self.machine.start_baseline_calibration()
        for index, (rmssd, hr) in enumerate(((50, 70), (51, 71), (49, 69)), start=1):
            result = self.sample(index, rmssd, hr)
        self.assertEqual(result["status"], "baseline_ready")

    def sample(self, timestamp, rmssd, hr, skin=None, ambient=None):
        return self.machine.evaluate(
            {
                "timestamp": timestamp,
                "rmssd_ms": rmssd,
                "heart_rate_bpm": hr,
                "skin_temperature_c": skin,
                "ambient_temperature_c": ambient,
            }
        )

    def test_baseline_uses_median_of_rest_samples(self):
        self.assertAlmostEqual(self.machine._baseline_rmssd, 50.0)
        self.assertAlmostEqual(self.machine._baseline_heart_rate, 70.0)

    def test_level_one_requires_persistent_twenty_percent_drop(self):
        self.assertEqual(self.sample(4, 39, 70)["level"], 0)
        result = self.sample(5, 39, 70)
        self.assertEqual(result["level"], 1)
        self.assertEqual(result["status"], "warning")

    def test_level_two_requires_persistent_severe_or_combined_change(self):
        self.assertEqual(self.sample(4, 29, 70)["level"], 0)
        result = self.sample(5, 29, 70)
        self.assertEqual(result["level"], 2)

    def test_combined_hr_and_rmssd_deviation_escalates_to_level_two(self):
        self.sample(4, 39, 90)
        result = self.sample(5, 39, 90)
        self.assertEqual(result["level"], 2)
        self.assertGreater(result["heart_rate_rise_percent"], 25)

    def test_skin_temperature_baseline_and_level_one_context(self):
        machine = WarningStateMachine(DemoThresholds(mild_persistence_samples=2, resting_baseline_samples=3))
        machine.start_baseline_calibration()
        for timestamp in range(1, 4):
            result = machine.evaluate({
                "timestamp": timestamp,
                "heart_rate_bpm": 70,
                "rmssd_ms": 50,
                "skin_temperature_c": 33.0,
                "ambient_temperature_c": 24.0,
            })
        self.assertEqual(result["temperature_baseline_samples"], 3)
        machine.evaluate({"timestamp": 4, "heart_rate_bpm": 70, "rmssd_ms": 50, "skin_temperature_c": 34.6})
        result = machine.evaluate({"timestamp": 5, "heart_rate_bpm": 70, "rmssd_ms": 50, "skin_temperature_c": 34.6})
        self.assertEqual(result["level"], 1)
        self.assertEqual(result["skin_temperature_c"], 34.6)
        self.assertGreater(result["skin_temperature_delta_c"], 1.5)

    def test_feedback_logger_persists_requested_evaluation_fields(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "feedback.csv"
            logger = FeedbackLogger(str(path))
            logger.append({
                "timestamp": 123456,
                "response_timestamp": 123789,
                "warning_level": 2,
                "rmssd_ms": 31.2,
                "skin_temperature_c": 34.1,
                "ambient_temperature_c": 23.0,
                "baseline_deviation_percent": 38.0,
                "user_response": "Not really",
                "event_id": "event-test",
            })
            with path.open(newline="", encoding="utf-8") as stream:
                rows = list(csv.DictReader(stream))
            self.assertEqual(len(rows), 1)
            self.assertEqual(rows[0]["user_response"], "Not really")
            self.assertEqual(rows[0]["skin_temperature_c"], "34.1")

    def test_manual_sos_is_simulation_only_and_clearable(self):
        sos = self.machine.manual_sos()
        self.assertEqual(sos["level"], 3)
        self.assertTrue(sos["simulated_only"])
        self.assertEqual(self.sample(4, 50, 70)["level"], 3)
        self.assertEqual(self.machine.clear_manual_sos()["level"], 0)

    def test_invalid_measurement_is_rejected(self):
        with self.assertRaises(ValueError):
            self.sample(8, 0, 70)

    def test_watch_event_logger_is_idempotent_across_instances(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "events.csv"
            event = {
                "session_id": str(uuid4()),
                "event_id": str(uuid4()),
                "event_type": "transition",
                "timestamp": 123456,
                "warning_level": 1,
                "state_transition": "NORMAL->MILD",
                "rmssd_ms": 39.0,
                "heart_rate_bpm": 70,
                "baseline_rmssd_ms": 50.0,
                "baseline_heart_rate_bpm": 70.0,
                "valid_ibi_sample_count": 20,
            }
            self.assertTrue(EventLogger(str(path)).append(event))
            self.assertFalse(EventLogger(str(path)).append(event))
            with path.open(newline="", encoding="utf-8") as stream:
                rows = list(csv.DictReader(stream))
            self.assertEqual(len(rows), 1)
            self.assertEqual(rows[0]["event_id"], event["event_id"])

    def test_telemetry_batch_persists_all_samples_and_rejects_invalid_data(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "events.csv"
            logger = EventLogger(str(path))
            batch = {
                "session_id": str(uuid4()),
                "event_id": str(uuid4()),
                "event_type": "telemetry_batch",
                "timestamp": 20000,
                "warning_level": 0,
                "valid_ibi_sample_count": 12,
                "samples": [
                    {"timestamp": 10000, "rmssd_ms": None, "heart_rate_bpm": 70,
                     "valid_ibi_sample_count": 3, "skin_temperature_c": None, "ambient_temperature_c": None},
                    {"timestamp": 20000, "rmssd_ms": 50.1, "heart_rate_bpm": 71,
                     "valid_ibi_sample_count": 12, "skin_temperature_c": 33.2, "ambient_temperature_c": 23.0},
                ],
            }
            self.assertTrue(logger.append(batch))
            self.assertFalse(logger.append(batch))
            with path.open(newline="", encoding="utf-8") as stream:
                rows = list(csv.DictReader(stream))
            self.assertEqual(len(rows), 1)
            self.assertEqual(len(json.loads(rows[0]["samples_json"])), 2)
            batch["event_id"] = str(uuid4())
            batch["samples"][1]["rmssd_ms"] = float("nan")
            with self.assertRaises(ValueError):
                logger.append(batch)

    def test_level_three_fallback_event_is_persisted_once(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "events.csv"
            logger = EventLogger(str(path))
            fallback = {
                "session_id": str(uuid4()),
                "event_id": str(uuid4()),
                "event_type": "sos_simulation",
                "timestamp": 30000,
                "warning_level": 3,
                "state_transition": "level_3_countdown_expired",
                "related_alert_event_id": str(uuid4()),
                "valid_ibi_sample_count": 0,
            }
            self.assertTrue(logger.append(fallback))
            self.assertFalse(EventLogger(str(path)).append(fallback))
            with path.open(newline="", encoding="utf-8") as stream:
                rows = list(csv.DictReader(stream))
            self.assertEqual(len(rows), 1)
            self.assertEqual(rows[0]["event_type"], "sos_simulation")
            fallback["event_id"] = str(uuid4())
            fallback["warning_level"] = 2
            with self.assertRaises(ValueError):
                logger.append(fallback)

    def test_transition_prompt_flag_is_stored_and_validated(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "events.csv"
            event = {
                "session_id": str(uuid4()), "event_id": str(uuid4()),
                "event_type": "transition", "timestamp": 12345,
                "warning_level": 1, "state_transition": "NORMAL->MILD",
                "valid_ibi_sample_count": 12, "prompt_requested": False,
            }
            self.assertTrue(EventLogger(str(path)).append(event))
            with path.open(newline="", encoding="utf-8") as stream:
                row = next(csv.DictReader(stream))
            self.assertEqual(row["prompt_requested"], "false")
            event["event_id"] = str(uuid4())
            event["prompt_requested"] = "false"
            with self.assertRaises(ValueError):
                EventLogger(str(path)).append(event)


if __name__ == "__main__":
    unittest.main()
