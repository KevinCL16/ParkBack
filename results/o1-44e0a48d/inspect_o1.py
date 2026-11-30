"""Summarize the O1 intake and the heading of its accepted GPS calibration windows."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import sys

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from analysis.gps_compare import accepted_gps_fixes
from analysis.pdr import detect_steps, load_recording, rotation_headings, synchronize_headings


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("recording", type=Path)
    args = parser.parse_args()
    output = Path(__file__).resolve().parent
    recording = load_recording(args.recording)
    meta = recording.metadata
    start_ns = meta["start_elapsed_realtime_ns"]
    raw, _, gps_time, gps, accuracy = accepted_gps_fixes(recording)
    steps, _ = detect_steps(recording, "detector")
    step_s = (steps - start_ns) / 1e9
    rotation_ns, rotation = rotation_headings(recording.events)
    directions = synchronize_headings(steps, rotation_ns, rotation)
    log = (output / "gps-calibration-jvm.txt").read_text(encoding="utf-8-sig")
    precision = re.search(r"GPS_STEP .*; ([\d.]+) m; (\d+) segments; ([\d.]+) m/step", log)
    if not precision:
        raise ValueError("Expected successful production Kotlin calibration replay.")
    spans = []
    for a, b, metres, count, length in re.findall(
        r"GPS_SPAN ([\d.]+)–([\d.]+) s, ([\d.]+) m, (\d+) steps, ([\d.]+) m/step", log
    ):
        i, j = [np.argmin(abs(gps_time - t)) for t in (float(a), float(b))]
        selected = (step_s > gps_time[i]) & (step_s <= gps_time[j])
        if abs(gps_time[i] - float(a)) > .01 or abs(gps_time[j] - float(b)) > .01 or selected.sum() != int(count):
            raise ValueError("Kotlin calibration span failed to align with the GPS and hardware step times.")
        reference = gps[j] - gps[i]
        imu = np.sum(np.sin(directions[selected]) + 1j * np.cos(directions[selected]))
        spans.append(dict(start_s=float(a), end_s=float(b), gps_m=float(metres), n_steps=int(count),
                          step_length_m=float(length), gps_bearing_deg=float(-np.angle(reference, deg=True) + 90) % 360,
                          imu_minus_gps_clockwise_deg=float(-np.angle(imu / reference, deg=True))))
    metres, count, length = precision.groups()
    if len(spans) != int(count):
        raise ValueError("Missing per-span calibration rows.")
    marks = recording.events[recording.events.sensor_type == "annotation"]
    result = dict(
        recording_version=meta["app_version"], session_id=meta["session_id"], preset=meta["field_test"],
        input_sha256=hashlib.sha256(args.recording.read_bytes()).hexdigest(), duration_s=meta["duration_ns"] / 1e9,
        recorded_step_length_m=meta["step_length"]["fallback_m"], hardware_steps=len(steps),
        hardware_first_step_s=step_s[0], gps_total=len(raw), gps_accepted=len(gps),
        gps_first_accepted_s=gps_time[0], median_reported_gps_accuracy_m=float(np.median(accuracy)),
        calibration_distance_m=float(metres), calibration_steps=sum(span["n_steps"] for span in spans),
        kotlin_step_length_m=float(length), display_step_length_m=round(float(length), 3),
        annotations=[dict(time_s=(int(row.timestamp_ns) - start_ns) / 1e9, label=row.annotation)
                     for row in marks.itertuples()],
        spans=spans,
    )
    (output / "report.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()
