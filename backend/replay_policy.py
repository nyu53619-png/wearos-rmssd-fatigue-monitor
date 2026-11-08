"""Approximate offline replay of the watch demo policy from exported telemetry.

Telemetry is sampled about every five seconds, while the watch evaluates on a
separate ten-second schedule. Replay states are exploratory, never a claim that
the watch made the same decision at the same instant.
"""

from __future__ import annotations

import argparse
import csv
import json
from collections import defaultdict
from datetime import datetime, timezone
from pathlib import Path

from analyze_events import load_events

LEVELS = ("NORMAL", "MILD", "MODERATE", "SOS_SIMULATION")
EVALUATION_INTERVAL_MS = 10_000
MAX_GAP_MS = 20_000
MIN_VALID_IBI = 10
MILD_RMSSD_DROP_PERCENT = 20
SEVERE_RMSSD_DROP_PERCENT = 40
EXTREME_RMSSD_DROP_PERCENT = 60
ELEVATED_HEART_RATE_PERCENT = 25
EXTREME_HEART_RATE_RISE_PERCENT = 40
MILD_SKIN_TEMPERATURE_DELTA_C = 1.5
SEVERE_SKIN_TEMPERATURE_DELTA_C = 3.0
EXTREME_SKIN_TEMPERATURE_DELTA_C = 4.0
PERSISTENCE_WINDOWS = 3


def optional_number(value):
    return None if value is None or value == "" else float(value)


def classify(sample: dict, baseline: tuple[float, float, float | None]) -> int:
    rmssd, heart_rate, skin = baseline
    rmssd_drop = max(0.0, (rmssd - float(sample["rmssd_ms"])) / rmssd * 100)
    heart_rise = max(0.0, (float(sample["heart_rate_bpm"]) - heart_rate) / heart_rate * 100)
    sample_skin = optional_number(sample.get("skin_temperature_c"))
    temp_delta = abs(sample_skin - skin) if sample_skin is not None and skin is not None else None
    mild_temp = temp_delta is not None and temp_delta >= MILD_SKIN_TEMPERATURE_DELTA_C
    severe_temp = temp_delta is not None and temp_delta >= SEVERE_SKIN_TEMPERATURE_DELTA_C
    extreme_temp = temp_delta is not None and temp_delta >= EXTREME_SKIN_TEMPERATURE_DELTA_C
    if (rmssd_drop >= EXTREME_RMSSD_DROP_PERCENT and heart_rise >= EXTREME_HEART_RATE_RISE_PERCENT) or (
            extreme_temp and heart_rise >= ELEVATED_HEART_RATE_PERCENT):
        return 3
    if (rmssd_drop >= SEVERE_RMSSD_DROP_PERCENT or (
            rmssd_drop >= MILD_RMSSD_DROP_PERCENT and heart_rise >= ELEVATED_HEART_RATE_PERCENT)
            or severe_temp or (mild_temp and (rmssd_drop >= MILD_RMSSD_DROP_PERCENT
                                              or heart_rise >= ELEVATED_HEART_RATE_PERCENT))):
        return 2
    return 1 if rmssd_drop >= MILD_RMSSD_DROP_PERCENT or mild_temp else 0


def replay(events: list[dict[str, str]]) -> list[dict]:
    """Replay at most one valid snapshot per 10 seconds, independently per session."""
    snapshots: dict[str, list[tuple[int, dict, tuple | None]]] = defaultdict(list)
    for event in events:
        if event["event_type"] != "telemetry_batch":
            continue
        baseline_rmssd = optional_number(event.get("baseline_rmssd_ms"))
        baseline_hr = optional_number(event.get("baseline_heart_rate_bpm"))
        baseline = (
            baseline_rmssd, baseline_hr,
            optional_number(event.get("baseline_skin_temperature_c")),
        ) if baseline_rmssd and baseline_rmssd > 0 and baseline_hr and baseline_hr > 0 else None
        for sample in json.loads(event["samples_json"]):
            snapshots[event["session_id"]].append((int(sample["timestamp"]), sample, baseline))

    rows = []
    for session_id, samples in sorted(snapshots.items()):
        level = 0
        pending = None
        count = 0
        last_selected = None
        last_baseline = None
        for timestamp, sample, baseline in sorted(samples, key=lambda item: item[0]):
            if last_selected is not None and timestamp - last_selected < EVALUATION_INTERVAL_MS:
                continue
            gap = last_selected is not None and timestamp - last_selected > MAX_GAP_MS
            last_selected = timestamp
            if gap or baseline != last_baseline:
                pending, count = None, 0
            if baseline != last_baseline and last_baseline is not None:
                level = 0
            last_baseline = baseline
            rmssd = optional_number(sample.get("rmssd_ms"))
            heart_rate = optional_number(sample.get("heart_rate_bpm"))
            valid = int(sample.get("valid_ibi_sample_count") or 0)
            accepted = (baseline is not None and rmssd is not None and rmssd >= 0
                        and heart_rate is not None and heart_rate > 0 and valid >= MIN_VALID_IBI)
            if not accepted:
                pending, count = None, 0
                candidate = None
                changed = False
            else:
                candidate = classify(sample, baseline)
                if candidate == level:
                    pending, count = None, 0
                elif candidate == pending:
                    count += 1
                else:
                    pending, count = candidate, 1
                changed = candidate != level and count >= PERSISTENCE_WINDOWS
                if changed:
                    level = candidate
                    pending, count = None, 0
            rows.append({
                "session_id": session_id, "timestamp": timestamp,
                "rmssd_ms": rmssd, "heart_rate_bpm": heart_rate,
                "valid_ibi_sample_count": valid, "accepted": accepted,
                "candidate_level": LEVELS[candidate] if candidate is not None else "",
                "replayed_level": LEVELS[level], "replayed_transition": changed,
            })
    return rows


def write_plot(rows: list[dict], events: list[dict[str, str]], path: Path) -> None:
    """Write an SVG of measured values with observed watch transitions marked."""
    values = [row for row in rows if row["rmssd_ms"] is not None or row["heart_rate_bpm"] is not None]
    if not values:
        path.write_text(
            '<svg xmlns="http://www.w3.org/2000/svg" width="900" height="460">'
            '<rect width="100%" height="100%" fill="white"/>'
            '<text x="72" y="220">No plottable RMSSD or heart-rate telemetry in this session.</text>'
            '</svg>', encoding="utf-8")
        return
    timestamps = [row["timestamp"] for row in values]
    start, end = min(timestamps), max(timestamps)
    span = max(1, end - start)
    width, height = 900, 460
    left, right = 72, 875
    graph_width = right - left
    def x(timestamp):
        return left + (timestamp - start) / span * graph_width
    def polyline(field, top, bottom, color):
        points = [row[field] for row in values if row[field] is not None]
        if not points:
            return ""
        maximum = max(1.0, max(points) * 1.1)
        segments = []
        current = []
        previous_timestamp = None
        for row in rows:
            value = row[field]
            timestamp = row["timestamp"]
            if value is None or (previous_timestamp is not None
                                 and timestamp - previous_timestamp > MAX_GAP_MS):
                if current:
                    segments.append(current)
                current = []
            if value is not None:
                current.append((x(timestamp), bottom - value / maximum * (bottom - top)))
            previous_timestamp = timestamp
        if current:
            segments.append(current)
        paths = []
        for segment in segments:
            coords = " ".join(f"{px:.1f},{py:.1f}" for px, py in segment)
            if len(segment) == 1:
                px, py = segment[0]
                paths.append(f'<circle cx="{px:.1f}" cy="{py:.1f}" r="3" fill="{color}"/>')
            else:
                paths.append(f'<polyline fill="none" stroke="{color}" stroke-width="2" '
                             f'points="{coords}"/>')
        return ("".join(paths) + f'<text x="74" y="{top + 15}" fill="{color}">'
                f'{field} (0 to {maximum:.1f})</text>')
    marks = []
    for event in events:
        if event["event_type"] != "transition":
            continue
        timestamp = int(event["timestamp"])
        if start <= timestamp <= end:
            px = x(timestamp)
            marks.append(f'<line x1="{px:.1f}" y1="52" x2="{px:.1f}" y2="420" '
                         'stroke="#aa5511" stroke-dasharray="5 4" opacity="0.7"/>')
    svg = (f'<svg xmlns="http://www.w3.org/2000/svg" width="{width}" height="{height}" '
           f'viewBox="0 0 {width} {height}"><rect width="100%" height="100%" fill="white"/>'
           '<text x="72" y="30" font-size="18">Exported telemetry and observed watch transitions</text>'
           '<text x="72" y="448" font-size="12">Dashed lines = observed watch transitions; '
           'gaps show missing telemetry. Replay is approximate.</text>'
           f'<text x="72" y="435" font-size="11">'
           f'{datetime.fromtimestamp(start / 1000, timezone.utc):%Y-%m-%d %H:%M:%S} UTC</text>'
           f'<text x="690" y="435" font-size="11">'
           f'{datetime.fromtimestamp(end / 1000, timezone.utc):%Y-%m-%d %H:%M:%S} UTC</text>'
           '<line x1="72" y1="52" x2="72" y2="420" stroke="#999"/>'
           '<line x1="72" y1="420" x2="875" y2="420" stroke="#999"/>'
           + "".join(marks)
           + polyline("rmssd_ms", 60, 225, "#1763a6")
           + polyline("heart_rate_bpm", 245, 410, "#227744") + '</svg>')
    path.write_text(svg, encoding="utf-8")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("event_csv", type=Path)
    parser.add_argument("--output-dir", type=Path, required=True)
    args = parser.parse_args()
    events = load_events(args.event_csv)
    rows = replay(events)
    args.output_dir.mkdir(parents=True, exist_ok=True)
    with (args.output_dir / "policy_replay.csv").open("w", newline="", encoding="utf-8") as stream:
        writer = csv.DictWriter(stream, fieldnames=("session_id", "timestamp", "rmssd_ms",
            "heart_rate_bpm", "valid_ibi_sample_count", "accepted", "candidate_level",
            "replayed_level", "replayed_transition"))
        writer.writeheader()
        writer.writerows(rows)
    for session_id in sorted({row["session_id"] for row in rows}):
        session_rows = [row for row in rows if row["session_id"] == session_id]
        session_events = [event for event in events if event["session_id"] == session_id]
        write_plot(session_rows, session_events, args.output_dir / f"trend_{session_id}.svg")
    print(f"Wrote {len(rows)} approximate replay windows to {args.output_dir}")


if __name__ == "__main__":
    main()
