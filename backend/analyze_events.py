"""Reproducible descriptive analysis of the watch's local event CSV.

`Normal` and `Not really` are subjective responses, not clinical ground truth.
The reported false-positive proxy uses only answered physiological alerts.
"""

from __future__ import annotations

import argparse
import csv
import json
from collections import defaultdict
from pathlib import Path
from statistics import mean
from typing import Any

from warning_backend import EventLogger

LEVELS = {"NORMAL": 0, "MILD": 1, "MODERATE": 2, "SOS_SIMULATION": 3}
ANSWERED = {"Normal", "Not really"}
SPARSE_TELEMETRY_GAP_MS = 10_000


def load_events(path: Path) -> list[dict[str, str]]:
    with path.open(newline="", encoding="utf-8") as stream:
        reader = csv.DictReader(stream)
        if tuple(reader.fieldnames or ()) not in (EventLogger.HEADERS, EventLogger.LEGACY_HEADERS):
            raise ValueError("Event CSV schema does not match the current watch logger")
        events = list(reader)
    for event in events:
        event.setdefault("prompt_requested", "")
    ids = [event["event_id"] for event in events]
    if len(ids) != len(set(ids)):
        raise ValueError("Event CSV contains duplicate event IDs")
    return events


def is_physiological_alert(event: dict[str, str]) -> bool:
    if event["event_type"] != "transition":
        return False
    if event["warning_reason"] == "MANUAL_SOS_SIMULATION":
        return False
    parts = event["state_transition"].split("->")
    return len(parts) == 2 and parts[0] in LEVELS and parts[1] in LEVELS and (
        LEVELS[parts[1]] > LEVELS[parts[0]] and LEVELS[parts[1]] > 0
    )


def prompt_status(event: dict[str, str]) -> bool | None:
    value = str(event.get("prompt_requested") or "").lower()
    if value == "true":
        return True
    if value == "false":
        return False
    if value == "":
        return None
    raise ValueError(f"Invalid prompt_requested value: {value}")


def analyze(events: list[dict[str, str]]) -> dict[str, Any]:
    alerts = {event["event_id"]: event for event in events if is_physiological_alert(event)}
    feedback_by_alert: dict[str, list[dict[str, str]]] = defaultdict(list)
    sessions: dict[str, dict[str, Any]] = defaultdict(lambda: {
        "physiological_alerts": 0,
        "prompt_requested_alerts": 0,
        "prompt_suppressed_transitions": 0,
        "unknown_prompt_transitions": 0,
        "answered_alerts": 0,
        "answered_known_prompts": 0,
        "unanswered_alerts": 0,
        "timed_out_alerts": 0,
        "normal_responses": 0,
        "not_really_responses": 0,
        "telemetry_samples": 0,
        "missing_rmssd_samples": 0,
        "rmssd_values": [],
        "telemetry_timestamps": [],
    })
    telemetry_batches = 0
    for event in events:
        session = sessions[event["session_id"]]
        if event["event_type"] == "feedback" and event["related_alert_event_id"]:
            feedback_by_alert[event["related_alert_event_id"]].append(event)
        elif event["event_type"] == "telemetry_batch":
            telemetry_batches += 1
            samples = json.loads(event["samples_json"])
            if not isinstance(samples, list):
                raise ValueError("Telemetry samples must be a list")
            for sample in samples:
                timestamp = int(sample["timestamp"])
                if timestamp <= 0:
                    raise ValueError("Telemetry sample timestamp must be positive")
                session["telemetry_timestamps"].append(timestamp)
                session["telemetry_samples"] += 1
                if sample.get("rmssd_ms") is None:
                    session["missing_rmssd_samples"] += 1
                else:
                    session["rmssd_values"].append(float(sample["rmssd_ms"]))

    for alert_id, alert in alerts.items():
        session = sessions[alert["session_id"]]
        session["physiological_alerts"] += 1
        status = prompt_status(alert)
        if status is True:
            session["prompt_requested_alerts"] += 1
        elif status is False:
            session["prompt_suppressed_transitions"] += 1
        else:
            session["unknown_prompt_transitions"] += 1
        responses = sorted(
            (item for item in feedback_by_alert.get(alert_id, [])
             if item["session_id"] == alert["session_id"]),
            key=lambda item: int(item["response_timestamp"] or item["timestamp"]),
        )
        if status is False and responses:
            raise ValueError("Feedback references a transition whose prompt was suppressed")
        if status is False:
            continue
        answer = next((item["user_response"] for item in responses
                       if item["user_response"] in ANSWERED), None)
        if answer is None:
            timed_out = any(item["user_response"] == "timeout" for item in responses)
            if status is True or timed_out:
                session["unanswered_alerts"] += 1
            if timed_out:
                session["timed_out_alerts"] += 1
        else:
            session["answered_alerts"] += 1
            if status is True:
                session["answered_known_prompts"] += 1
            if answer == "Normal":
                session["normal_responses"] += 1
            else:
                session["not_really_responses"] += 1

    session_rows = []
    for session_id, values in sorted(sessions.items()):
        rmssd_values = values.pop("rmssd_values")
        timestamps = sorted(set(values.pop("telemetry_timestamps")))
        gaps = [later - earlier for earlier, later in zip(timestamps, timestamps[1:])]
        session_rows.append({
            "session_id": session_id,
            **values,
            "telemetry_gaps_over_10s": sum(gap > SPARSE_TELEMETRY_GAP_MS for gap in gaps),
            "max_telemetry_gap_ms": max(gaps, default=None),
            "mean_rmssd_ms": round(mean(rmssd_values), 2) if rmssd_values else None,
            "response_coverage": round(
                values["answered_known_prompts"] / values["prompt_requested_alerts"], 4,
            ) if values["prompt_requested_alerts"] and not values["unknown_prompt_transitions"] else None,
            "false_positive_proxy_rate": round(
                values["normal_responses"] / values["answered_alerts"], 4,
            ) if values["answered_alerts"] else None,
        })

    alerts_count = len(alerts)
    answered = sum(row["answered_alerts"] for row in session_rows)
    normal = sum(row["normal_responses"] for row in session_rows)
    prompted = sum(row["prompt_requested_alerts"] for row in session_rows)
    unknown = sum(row["unknown_prompt_transitions"] for row in session_rows)
    answered_known = sum(row["answered_known_prompts"] for row in session_rows)
    return {
        "sessions": session_rows,
        "totals": {
            "sessions": len(session_rows),
            "physiological_alerts": alerts_count,
            "prompt_requested_alerts": prompted,
            "prompt_suppressed_transitions": sum(row["prompt_suppressed_transitions"] for row in session_rows),
            "unknown_prompt_transitions": unknown,
            "answered_alerts": answered,
            "answered_known_prompts": answered_known,
            "unanswered_alerts": sum(row["unanswered_alerts"] for row in session_rows),
            "timed_out_alerts": sum(row["timed_out_alerts"] for row in session_rows),
            "normal_responses": normal,
            "not_really_responses": answered - normal,
            "response_coverage": round(answered_known / prompted, 4) if prompted and not unknown else None,
            "false_positive_proxy_rate": round(normal / answered, 4) if answered else None,
            "telemetry_batches": telemetry_batches,
            "telemetry_samples": sum(row["telemetry_samples"] for row in session_rows),
            "missing_rmssd_samples": sum(row["missing_rmssd_samples"] for row in session_rows),
            "telemetry_gaps_over_10s": sum(row["telemetry_gaps_over_10s"] for row in session_rows),
            "max_telemetry_gap_ms": max(
                (row["max_telemetry_gap_ms"] for row in session_rows
                 if row["max_telemetry_gap_ms"] is not None), default=None,
            ),
        },
        "interpretation": (
            "Response coverage uses only explicitly requested prompts and is unavailable when "
            "older transitions have unknown prompt status. A requested prompt is not proof it was seen. "
            "Missing RMSSD counts only exported samples with an empty value. Gaps over 10 seconds "
            "flag sparse exported telemetry, not an exact count of lost samples. "
            "Normal during an alert is a subjective false-positive proxy, not verified ground truth. "
            "No sensitivity, specificity, clinical validity, or fatigue diagnosis is inferred."
        ),
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("event_csv", type=Path, help="event CSV from the local backend or phone export")
    parser.add_argument("--output-dir", type=Path, help="Optional directory for summary.json and sessions.csv")
    args = parser.parse_args()
    report = analyze(load_events(args.event_csv))
    print(json.dumps(report, indent=2))
    if args.output_dir:
        args.output_dir.mkdir(parents=True, exist_ok=True)
        (args.output_dir / "summary.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        rows = report["sessions"]
        with (args.output_dir / "sessions.csv").open("w", newline="", encoding="utf-8") as stream:
            fields = (
                "session_id", "physiological_alerts", "prompt_requested_alerts",
                "prompt_suppressed_transitions", "unknown_prompt_transitions",
                "answered_alerts", "answered_known_prompts", "unanswered_alerts", "timed_out_alerts",
                "normal_responses", "not_really_responses", "telemetry_samples",
                "missing_rmssd_samples", "telemetry_gaps_over_10s", "max_telemetry_gap_ms",
                "mean_rmssd_ms", "response_coverage",
                "false_positive_proxy_rate",
            )
            writer = csv.DictWriter(stream, fieldnames=fields)
            writer.writeheader()
            writer.writerows(rows)


if __name__ == "__main__":
    main()
