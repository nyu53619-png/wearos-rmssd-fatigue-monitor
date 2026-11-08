import csv
import json
import re
import tempfile
import unittest
from pathlib import Path
from uuid import uuid4

from analyze_events import analyze, load_events
from warning_backend import EventLogger


class AnalyzeEventsTests(unittest.TestCase):
    def test_phone_csv_columns_match_backend_event_schema(self):
        source = (Path(__file__).resolve().parents[1] / "phone" / "src" / "main" / "java"
                  / "com" / "example" / "rmssdwatch" / "phone" / "PhoneEventCsvExporter.kt")
        declarations = source.read_text(encoding="utf-8").split("val headers = listOf(", 1)[1].split(")", 1)[0]
        self.assertEqual(tuple(re.findall(r'"([a-z_]+)"', declarations)), EventLogger.HEADERS)

    def test_response_proxy_excludes_manual_sos_and_missing_answers(self):
        session = str(uuid4())
        alert_one = str(uuid4())
        alert_two = str(uuid4())
        manual = str(uuid4())
        events = [
            self.row(session, alert_one, "transition", 1, "NORMAL->MILD", "MILD_RMSSD_OR_TEMPERATURE_DEVIATION"),
            self.row(session, alert_two, "transition", 2, "MILD->MODERATE", "SUSTAINED_OR_COMBINED_DEVIATION"),
            self.row(session, manual, "transition", 3, "MODERATE->SOS_SIMULATION", "MANUAL_SOS_SIMULATION"),
            self.row(session, str(uuid4()), "feedback", 1, "feedback", "", "Normal", alert_one),
            self.row(session, str(uuid4()), "feedback", 2, "feedback", "", "timeout", alert_two),
            self.row(session, str(uuid4()), "feedback", 3, "feedback", "", "Not really", manual),
        ]
        report = analyze(events)
        self.assertEqual(report["totals"]["physiological_alerts"], 2)
        self.assertEqual(report["totals"]["answered_alerts"], 1)
        self.assertEqual(report["totals"]["timed_out_alerts"], 1)
        self.assertEqual(report["totals"]["false_positive_proxy_rate"], 1.0)

    def test_telemetry_missingness_and_mean(self):
        session = str(uuid4())
        batch = self.row(session, str(uuid4()), "telemetry_batch", 0, "none", "")
        batch["samples_json"] = json.dumps([
            {"timestamp": 1, "rmssd_ms": None},
            {"timestamp": 2, "rmssd_ms": 40.0},
            {"timestamp": 3, "rmssd_ms": 60.0},
        ])
        totals = analyze([batch])
        self.assertEqual(totals["totals"]["telemetry_samples"], 3)
        self.assertEqual(totals["totals"]["missing_rmssd_samples"], 1)
        self.assertEqual(totals["sessions"][0]["mean_rmssd_ms"], 50.0)

    def test_sparse_exported_telemetry_is_reported_as_gaps_not_lost_sample_count(self):
        session = str(uuid4())
        batch = self.row(session, str(uuid4()), "telemetry_batch", 0, "none", "")
        batch["samples_json"] = json.dumps([
            {"timestamp": 1_000, "rmssd_ms": 50.0},
            {"timestamp": 6_000, "rmssd_ms": 49.0},
            {"timestamp": 21_000, "rmssd_ms": 48.0},
            {"timestamp": 21_000, "rmssd_ms": 48.0},
            {"timestamp": 26_000, "rmssd_ms": 47.0},
        ])
        report = analyze([batch])
        session_row = report["sessions"][0]

        self.assertEqual(session_row["telemetry_samples"], 5)
        self.assertEqual(session_row["missing_rmssd_samples"], 0)
        self.assertEqual(session_row["telemetry_gaps_over_10s"], 1)
        self.assertEqual(session_row["max_telemetry_gap_ms"], 15_000)
        self.assertEqual(report["totals"]["telemetry_gaps_over_10s"], 1)
        self.assertEqual(report["totals"]["max_telemetry_gap_ms"], 15_000)

    def test_response_coverage_excludes_suppressed_transitions(self):
        session = str(uuid4())
        answered = str(uuid4())
        suppressed = str(uuid4())
        timed_out = str(uuid4())
        alerts = [
            self.row(session, answered, "transition", 1, "NORMAL->MILD", "MILD_RMSSD_OR_TEMPERATURE_DEVIATION"),
            self.row(session, suppressed, "transition", 1, "NORMAL->MILD", "MILD_RMSSD_OR_TEMPERATURE_DEVIATION"),
            self.row(session, timed_out, "transition", 2, "MILD->MODERATE", "SUSTAINED_OR_COMBINED_DEVIATION"),
        ]
        for alert, requested in zip(alerts, ("true", "false", "true")):
            alert["prompt_requested"] = requested
        feedback = [
            self.row(session, str(uuid4()), "feedback", 1, "feedback", "", "Normal", answered),
            self.row(session, str(uuid4()), "feedback", 2, "feedback", "", "timeout", timed_out),
        ]
        totals = analyze(alerts + feedback)["totals"]
        self.assertEqual(totals["physiological_alerts"], 3)
        self.assertEqual(totals["prompt_requested_alerts"], 2)
        self.assertEqual(totals["prompt_suppressed_transitions"], 1)
        self.assertEqual(totals["unanswered_alerts"], 1)
        self.assertEqual(totals["timed_out_alerts"], 1)
        self.assertEqual(totals["response_coverage"], 0.5)
        self.assertEqual(totals["false_positive_proxy_rate"], 1.0)

    def test_legacy_unknown_prompt_status_does_not_invent_response_coverage(self):
        session = str(uuid4())
        alert = self.row(session, str(uuid4()), "transition", 1, "NORMAL->MILD", "MILD_RMSSD_OR_TEMPERATURE_DEVIATION")
        totals = analyze([alert])["totals"]
        self.assertEqual(totals["unknown_prompt_transitions"], 1)
        self.assertEqual(totals["unanswered_alerts"], 0)
        self.assertIsNone(totals["response_coverage"])

    def test_reads_logger_csv_and_rejects_duplicate_ids(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "events.csv"
            event = {
                "session_id": str(uuid4()), "event_id": str(uuid4()),
                "event_type": "transition", "timestamp": 1, "warning_level": 1,
                "state_transition": "NORMAL->MILD", "warning_reason": "MILD_RMSSD_OR_TEMPERATURE_DEVIATION",
                "valid_ibi_sample_count": 12,
            }
            EventLogger(str(path)).append(event)
            self.assertEqual(len(load_events(path)), 1)
            with path.open("a", newline="", encoding="utf-8") as stream:
                csv.DictWriter(stream, fieldnames=EventLogger.HEADERS).writerow(event)
            with self.assertRaises(ValueError):
                load_events(path)

    def test_reads_legacy_csv_and_keeps_prompt_status_unknown(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "legacy.csv"
            first = self.row(str(uuid4()), str(uuid4()), "transition", 1, "NORMAL->MILD", "MILD_RMSSD_OR_TEMPERATURE_DEVIATION")
            with path.open("w", newline="", encoding="utf-8") as stream:
                writer = csv.DictWriter(stream, fieldnames=EventLogger.LEGACY_HEADERS)
                writer.writeheader()
                writer.writerow(first)
            second = {**first, "event_id": str(uuid4()), "prompt_requested": True,
                      "related_alert_event_id": None, "valid_ibi_sample_count": 10}
            self.assertTrue(EventLogger(str(path)).append(second))
            events = load_events(path)
            self.assertEqual(len(events), 2)
            self.assertTrue(all(event["prompt_requested"] == "" for event in events))

    @staticmethod
    def row(session, event_id, kind, level, transition, reason, response="", related=""):
        return {
            "session_id": session, "event_id": event_id, "event_type": kind,
            "timestamp": "1000", "warning_level": str(level),
            "state_transition": transition, "warning_reason": reason,
            "related_alert_event_id": related, "user_response": response,
            "response_timestamp": "2000", "samples_json": "",
        }


if __name__ == "__main__":
    unittest.main()
