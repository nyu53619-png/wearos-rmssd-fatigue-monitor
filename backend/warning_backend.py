"""Local-only warning-state backend for the RMSSDWatch engineering prototype.

This service is not a medical device and its configurable thresholds are
demonstration values for statistical/biofeedback evaluation, not clinical
standards. This is not a medical diagnostic system and temperature is not used
for fever detection. Sensor samples and baseline are
kept in memory. Explicit warning-feedback records append to a local CSV file;
the server does not upload health data.
"""

from __future__ import annotations

import argparse
import csv
import json
import math
import threading
from dataclasses import asdict, dataclass
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from statistics import median
from typing import Any
from urllib.parse import urlparse
from uuid import UUID, uuid4


@dataclass(frozen=True)
class DemoThresholds:
    """Editable engineering-demo thresholds; never interpret as clinical."""

    mild_rmssd_drop_percent: float = 20.0
    severe_rmssd_drop_percent: float = 40.0
    heart_rate_rise_percent: float = 25.0
    mild_skin_temperature_delta_c: float = 1.5
    severe_skin_temperature_delta_c: float = 3.0
    mild_persistence_samples: int = 3
    severe_persistence_samples: int = 3
    resting_baseline_samples: int = 30


class WarningStateMachine:
    def __init__(self, thresholds: DemoThresholds | None = None) -> None:
        self.thresholds = thresholds or DemoThresholds()
        self._baseline_rmssd: float | None = None
        self._baseline_heart_rate: float | None = None
        self._calibration: list[tuple[float, float, float | None, float | None]] | None = None
        self._baseline_skin_temperature: float | None = None
        self._baseline_ambient_temperature: float | None = None
        self._mild_count = 0
        self._severe_count = 0
        self._level = 0
        self._manual_sos_active = False

    def start_baseline_calibration(self) -> dict[str, Any]:
        if self._manual_sos_active:
            raise ValueError("Dismiss the SOS simulation before starting a new demo baseline")
        self._calibration = []
        self._mild_count = 0
        self._severe_count = 0
        self._level = 0
        return {
            "level": 0,
            "status": "calibrating",
            "message": "Baseline calibration started. Stay still and relaxed for the demo samples.",
            "samples_required": self.thresholds.resting_baseline_samples,
            "samples_collected": 0,
            "thresholds": asdict(self.thresholds),
        }

    def evaluate(self, sample: dict[str, Any]) -> dict[str, Any]:
        timestamp = int(sample["timestamp"])
        heart_rate = float(sample["heart_rate_bpm"])
        rmssd = float(sample["rmssd_ms"])
        skin_temperature = self._optional_temperature(sample.get("skin_temperature_c"), "skin_temperature_c")
        ambient_temperature = self._optional_temperature(sample.get("ambient_temperature_c"), "ambient_temperature_c")
        if timestamp <= 0 or not math.isfinite(heart_rate) or not math.isfinite(rmssd):
            raise ValueError("timestamp, heart_rate_bpm, and rmssd_ms must be finite positive values")
        if heart_rate <= 0 or rmssd <= 0:
            raise ValueError("heart_rate_bpm and rmssd_ms must be greater than zero")

        if self._manual_sos_active:
            return self._result(
                level=3,
                status="sos_simulation",
                message="LEVEL 3 SOS SIMULATION. No call or message was sent to emergency services.",
                timestamp=timestamp,
                rmssd=rmssd,
                heart_rate=heart_rate,
                simulated_only=True,
            )

        if self._calibration is not None:
            self._calibration.append((rmssd, heart_rate, skin_temperature, ambient_temperature))
            collected = len(self._calibration)
            if collected >= self.thresholds.resting_baseline_samples:
                self._baseline_rmssd = float(median(value[0] for value in self._calibration))
                self._baseline_heart_rate = float(median(value[1] for value in self._calibration))
                skin_samples = [value[2] for value in self._calibration if value[2] is not None]
                ambient_samples = [value[3] for value in self._calibration if value[3] is not None]
                self._baseline_skin_temperature = float(median(skin_samples)) if skin_samples else None
                self._baseline_ambient_temperature = float(median(ambient_samples)) if ambient_samples else None
                self._calibration = None
                return self._result(
                    level=0,
                    status="baseline_ready",
                    message="Personal demo baseline saved from the calibration samples.",
                    timestamp=timestamp,
                    rmssd=rmssd,
                    heart_rate=heart_rate,
                    skin_temperature_c=skin_temperature,
                    ambient_temperature_c=ambient_temperature,
                    samples_collected=collected,
                    temperature_baseline_samples=len(skin_samples),
                )
            return self._result(
                level=0,
                status="calibrating",
                message="Collecting resting baseline samples; warning evaluation is paused.",
                timestamp=timestamp,
                rmssd=rmssd,
                heart_rate=heart_rate,
                skin_temperature_c=skin_temperature,
                ambient_temperature_c=ambient_temperature,
                samples_collected=collected,
            )

        if self._baseline_rmssd is None or self._baseline_heart_rate is None:
            return self._result(
                level=0,
                status="baseline_required",
                message="Set a resting baseline before evaluating demo warning levels.",
                timestamp=timestamp,
                rmssd=rmssd,
                heart_rate=heart_rate,
                skin_temperature_c=skin_temperature,
                ambient_temperature_c=ambient_temperature,
            )

        rmssd_drop = max(0.0, (self._baseline_rmssd - rmssd) / self._baseline_rmssd * 100.0)
        heart_rate_rise = max(
            0.0,
            (heart_rate - self._baseline_heart_rate) / self._baseline_heart_rate * 100.0,
        )
        skin_temperature_delta = (
            abs(skin_temperature - self._baseline_skin_temperature)
            if skin_temperature is not None and self._baseline_skin_temperature is not None
            else None
        )
        temperature_deviation = (
            skin_temperature_delta is not None
            and skin_temperature_delta >= self.thresholds.mild_skin_temperature_delta_c
        )
        severe_candidate = rmssd_drop >= self.thresholds.severe_rmssd_drop_percent or (
            rmssd_drop >= self.thresholds.mild_rmssd_drop_percent
            and heart_rate_rise >= self.thresholds.heart_rate_rise_percent
        ) or (
            temperature_deviation
            and (rmssd_drop >= self.thresholds.mild_rmssd_drop_percent or heart_rate_rise >= self.thresholds.heart_rate_rise_percent)
        ) or (
            skin_temperature_delta is not None
            and skin_temperature_delta >= self.thresholds.severe_skin_temperature_delta_c
        )
        mild_candidate = rmssd_drop >= self.thresholds.mild_rmssd_drop_percent or temperature_deviation

        self._severe_count = self._severe_count + 1 if severe_candidate else 0
        self._mild_count = self._mild_count + 1 if mild_candidate else 0

        if self._severe_count >= self.thresholds.severe_persistence_samples:
            level, status, message = (
                2,
                "warning",
                "Level 2 demo alert: sustained mock RMSSD/temperature deviation or combined anomalies. Consider a pause.",
            )
        elif self._mild_count >= self.thresholds.mild_persistence_samples:
            level, status, message = (
                1,
                "warning",
                "Level 1 demo alert: sustained RMSSD decrease or skin-temperature fluctuation relative to the demo baseline.",
            )
        else:
            level, status, message = 0, "normal", "No demo warning condition is currently sustained."

        previous_level = self._level
        self._level = level
        return self._result(
            level=level,
            status=status,
            message=message,
            timestamp=timestamp,
            rmssd=rmssd,
            heart_rate=heart_rate,
            skin_temperature_c=skin_temperature,
            ambient_temperature_c=ambient_temperature,
            rmssd_drop_percent=round(rmssd_drop, 1),
            heart_rate_rise_percent=round(heart_rate_rise, 1),
            skin_temperature_delta_c=round(skin_temperature_delta, 2) if skin_temperature_delta is not None else None,
            baseline_deviation_percent=round(rmssd_drop, 1),
            alert_changed=(level != previous_level),
            event_id=uuid4().hex if level > 0 and level != previous_level else None,
        )

    def manual_sos(self) -> dict[str, Any]:
        """Return an explicit, simulated Level 3; never contacts anyone."""
        self._level = 3
        self._manual_sos_active = True
        return {
            "level": 3,
            "status": "sos_simulation",
            "message": "LEVEL 3 SOS SIMULATION. No call or message was sent to emergency services.",
            "simulated_only": True,
        }

    def clear_manual_sos(self) -> dict[str, Any]:
        self._level = 0
        self._manual_sos_active = False
        self._mild_count = 0
        self._severe_count = 0
        return {"level": 0, "status": "cleared", "message": "SOS simulation dismissed."}

    def health(self) -> dict[str, Any]:
        return {
            "ok": True,
            "prototype_only": True,
            "baseline_ready": self._baseline_rmssd is not None,
            "temperature_baseline_ready": self._baseline_skin_temperature is not None,
            "calibrating": self._calibration is not None,
            "samples_collected": len(self._calibration or []),
            "samples_required": self.thresholds.resting_baseline_samples,
            "thresholds": asdict(self.thresholds),
        }

    def _result(self, **values: Any) -> dict[str, Any]:
        baseline = {
            "baseline_rmssd_ms": self._baseline_rmssd,
            "baseline_heart_rate_bpm": self._baseline_heart_rate,
            "baseline_skin_temperature_c": self._baseline_skin_temperature,
            "baseline_ambient_temperature_c": self._baseline_ambient_temperature,
        }
        return {**baseline, **values, "prototype_only": True}

    @staticmethod
    def _optional_temperature(value: Any, name: str) -> float | None:
        if value is None:
            return None
        result = float(value)
        if not math.isfinite(result) or not -50.0 <= result <= 100.0:
            raise ValueError(f"{name} must be null or a finite Celsius value from -50 to 100")
        return result


class FeedbackLogger:
    """Append explicit self-assessment feedback to a local CSV file."""

    HEADERS = ("timestamp", "response_timestamp", "warning_level", "rmssd_ms", "skin_temperature_c", "ambient_temperature_c", "baseline_deviation_percent", "user_response", "event_id")

    def __init__(self, path: str) -> None:
        self.path = path
        self._lock = threading.Lock()

    def append(self, event: dict[str, Any]) -> None:
        timestamp = int(event["timestamp"])
        response_timestamp = int(event.get("response_timestamp", timestamp))
        level = int(event["warning_level"])
        response = str(event["user_response"])
        if timestamp <= 0 or response_timestamp <= 0 or level not in (1, 2, 3) or response not in ("Normal", "Not really", "timeout", "superseded", "dismissed"):
            raise ValueError("feedback requires timestamp, warning_level 1-3, and a valid response")
        rmssd = event.get("rmssd_ms")
        deviation = event.get("baseline_deviation_percent")
        if rmssd is not None and (not math.isfinite(float(rmssd)) or float(rmssd) <= 0):
            raise ValueError("rmssd_ms must be null or a finite positive number")
        if deviation is not None and not math.isfinite(float(deviation)):
            raise ValueError("baseline_deviation_percent must be null or finite")
        with self._lock:
            try:
                with open(self.path, "r", newline="", encoding="utf-8"):
                    exists = True
            except FileNotFoundError:
                exists = False
            with open(self.path, "a", newline="", encoding="utf-8") as stream:
                writer = csv.DictWriter(stream, fieldnames=self.HEADERS)
                if not exists:
                    writer.writeheader()
                writer.writerow({key: event.get(key) for key in self.HEADERS})


class EventLogger:
    """Persist watch decisions and responses exactly once by event UUID."""

    LEGACY_HEADERS = (
        "session_id", "event_id", "event_type", "timestamp", "warning_level",
        "state_transition", "warning_reason", "rmssd_ms", "heart_rate_bpm", "baseline_rmssd_ms",
        "baseline_heart_rate_bpm", "baseline_skin_temperature_c",
        "baseline_ambient_temperature_c", "valid_ibi_sample_count",
        "skin_temperature_c", "ambient_temperature_c", "user_response",
        "response_timestamp", "related_alert_event_id", "samples_json",
    )
    HEADERS = LEGACY_HEADERS + ("prompt_requested",)

    def __init__(self, path: str) -> None:
        self.path = Path(path)
        self._lock = threading.Lock()

    def append(self, event: dict[str, Any]) -> bool:
        row = self._validate(event)
        with self._lock:
            self.path.parent.mkdir(parents=True, exist_ok=True)
            exists = self.path.exists()
            headers = self.HEADERS
            if exists:
                with self.path.open("r", newline="", encoding="utf-8") as stream:
                    reader = csv.DictReader(stream)
                    headers = tuple(reader.fieldnames or ())
                    if headers not in (self.HEADERS, self.LEGACY_HEADERS):
                        raise ValueError("Existing event log has a different schema; use a new --event-log path")
                    if any(saved.get("event_id") == row["event_id"] for saved in reader):
                        return False
            with self.path.open("a", newline="", encoding="utf-8") as stream:
                writer = csv.DictWriter(stream, fieldnames=headers)
                if not exists:
                    writer.writeheader()
                writer.writerow({key: row[key] for key in headers})
        return True

    @classmethod
    def _validate(cls, event: dict[str, Any]) -> dict[str, Any]:
        row = {key: event.get(key) for key in cls.HEADERS}
        for key in ("session_id", "event_id"):
            row[key] = str(UUID(str(row[key])))
        if row["event_type"] not in ("transition", "feedback", "telemetry_batch", "sos_simulation"):
            raise ValueError("event_type must be transition, feedback, telemetry_batch, or sos_simulation")
        prompt_requested = event.get("prompt_requested")
        if prompt_requested is not None and (row["event_type"] != "transition" or not isinstance(prompt_requested, bool)):
            raise ValueError("prompt_requested must be a boolean on transition events")
        row["prompt_requested"] = str(prompt_requested).lower() if prompt_requested is not None else None
        if int(row["timestamp"]) <= 0 or int(row["warning_level"]) not in range(4):
            raise ValueError("timestamp or warning_level is invalid")
        if int(row["valid_ibi_sample_count"] or 0) < 0:
            raise ValueError("valid_ibi_sample_count must be nonnegative")
        for key in (
            "rmssd_ms", "heart_rate_bpm", "baseline_rmssd_ms", "baseline_heart_rate_bpm",
            "baseline_skin_temperature_c", "baseline_ambient_temperature_c",
            "skin_temperature_c", "ambient_temperature_c",
        ):
            if row[key] is not None and not math.isfinite(float(row[key])):
                raise ValueError(f"{key} must be finite")
        if row["response_timestamp"] is not None and int(row["response_timestamp"]) <= 0:
            raise ValueError("response_timestamp must be positive")
        if row["related_alert_event_id"] is not None:
            row["related_alert_event_id"] = str(UUID(str(row["related_alert_event_id"])))
        if row["event_type"] == "sos_simulation" and (
            int(row["warning_level"]) != 3
            or row["state_transition"] != "level_3_countdown_expired"
            or row["related_alert_event_id"] is None
        ):
            raise ValueError("sos_simulation requires Level 3 countdown expiry and a related alert ID")
        if row["event_type"] == "telemetry_batch":
            samples = event.get("samples")
            if not isinstance(samples, list) or not 1 <= len(samples) <= 5:
                raise ValueError("telemetry_batch needs 1 to 5 samples")
            for sample in samples:
                if not isinstance(sample, dict) or int(sample["timestamp"]) <= 0:
                    raise ValueError("telemetry sample needs a positive timestamp")
                if int(sample["valid_ibi_sample_count"]) < 0:
                    raise ValueError("telemetry sample count must be nonnegative")
                for key in ("rmssd_ms", "heart_rate_bpm", "skin_temperature_c", "ambient_temperature_c"):
                    if sample.get(key) is not None and not math.isfinite(float(sample[key])):
                        raise ValueError(f"telemetry {key} must be finite")
            row["samples_json"] = json.dumps(samples, separators=(",", ":"))
        else:
            row["samples_json"] = None
        return row


class RequestHandler(BaseHTTPRequestHandler):
    machine = WarningStateMachine()
    feedback_logger = FeedbackLogger("feedback-events.csv")
    event_logger = EventLogger("watch-events.csv")

    def do_GET(self) -> None:
        if urlparse(self.path).path != "/health":
            self._send(404, {"error": "not_found"})
            return
        self._send(200, self.machine.health())

    def do_POST(self) -> None:
        path = urlparse(self.path).path
        try:
            body = self._read_json()
            if path == "/api/baseline/start":
                result = self.machine.start_baseline_calibration()
            elif path == "/api/measurements":
                result = self.machine.evaluate(body)
            elif path == "/api/sos":
                result = self.machine.manual_sos()
            elif path == "/api/sos/clear":
                result = self.machine.clear_manual_sos()
            elif path == "/api/feedback":
                self.feedback_logger.append(body)
                result = {"status": "logged", "message": "Feedback appended to the local evaluation log.", "prototype_only": True}
            elif path == "/api/events":
                created = self.event_logger.append(body)
                result = {"status": "logged" if created else "duplicate", "prototype_only": True}
            else:
                self._send(404, {"error": "not_found"})
                return
            self._send(200, result)
        except (ValueError, KeyError, TypeError, json.JSONDecodeError) as error:
            self._send(400, {"error": "invalid_request", "message": str(error)})

    def log_message(self, format: str, *args: Any) -> None:
        # Avoid printing biometric payloads or values to the console.
        print("local warning backend:", format % args)

    def _read_json(self) -> dict[str, Any]:
        length = int(self.headers.get("Content-Length", "0"))
        if length <= 0 or length > 16_384:
            raise ValueError("request body must be between 1 and 16384 bytes")
        data = json.loads(self.rfile.read(length).decode("utf-8"))
        if not isinstance(data, dict):
            raise ValueError("request body must be a JSON object")
        return data

    def _send(self, status: int, value: dict[str, Any]) -> None:
        encoded = json.dumps(value, separators=(",", ":")).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(encoded)))
        self.end_headers()
        self.wfile.write(encoded)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", default="127.0.0.1", help="Bind address; use 0.0.0.0 only on a trusted private LAN")
    parser.add_argument("--port", type=int, default=8000)
    parser.add_argument(
        "--feedback-log",
        default=str(Path(__file__).with_name("feedback-events.csv")),
        help="Local CSV output path for explicit warning feedback",
    )
    parser.add_argument(
        "--event-log",
        default=str(Path(__file__).with_name("watch-events.csv")),
        help="Local CSV output for watch decisions and subjective responses",
    )
    args = parser.parse_args()
    RequestHandler.machine = WarningStateMachine()
    RequestHandler.feedback_logger = FeedbackLogger(args.feedback_log)
    RequestHandler.event_logger = EventLogger(args.event_log)
    server = ThreadingHTTPServer((args.host, args.port), RequestHandler)
    print(f"Prototype backend listening on {args.host}:{args.port}; event and feedback CSVs stay local.")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("Stopping local prototype backend.")
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
