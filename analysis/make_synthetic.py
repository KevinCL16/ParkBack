"""Deterministic software fixture only; NOT training data or evidence of field accuracy."""
import argparse
import csv
import io
import json
from pathlib import Path
import zipfile

import numpy as np

if __package__:
    from .pdr import ARITIES, COLUMNS, GAME_VECTOR
else:
    from pdr import ARITIES, COLUMNS, GAME_VECTOR

BASE_NS = 9_876_543_210_123_456  # Deliberately exceeds float64's exact-integer range.


def create_fixture(path, detector=True):
    rows = []

    def add(seconds, sensor_type, values=(), annotation=""):
        rows.append([BASE_NS + round(seconds * 1e9), sensor_type, -1 if annotation else 3,
                     len(values), *values, *([""] * (5 - len(values))), annotation])

    step_times = 1.0 + np.arange(20) * 0.6
    add(0, "annotation", annotation="session_start")
    for t in np.arange(701) * 0.02:
        heading = np.clip((t - 6.55) / 0.3, 0, 1) * np.pi / 2
        pulse = 1.7 * np.exp(-0.5 * ((t - step_times) / 0.055) ** 2).sum()
        add(t, "accelerometer", [0., 0., 9.80665 + pulse])
        add(t, "gyroscope", [0., 0., -np.pi / 0.6 if 6.55 <= t <= 6.85 else 0.])
        add(t, "rotation_vector", [0., 0., -np.sin(heading / 2), np.cos(heading / 2), 0.1])
        # World magnetic field (north/up) rotated back to device coordinates.
        if round(t * 50) % 2 == 0:
            add(t, "magnetometer", [-25 * np.sin(heading), 25 * np.cos(heading), -40.])
        if round(t * 50) % 10 == 0:
            add(t, "pressure", [1013.25])
    if detector:
        for t in step_times:
            add(t, "step_detector", [1.])
    add(6.7, "annotation", annotation="turn_right")
    add(14, "annotation", annotation="session_stop")
    rows.sort(key=lambda row: row[0])
    sensors = []
    periods = {"accelerometer": 10_000, "gyroscope": 10_000, "rotation_vector": 10_000,
               "magnetometer": 20_000, "step_detector": 0, "pressure": 200_000}
    for sensor_type in ARITIES:
        if sensor_type in {"annotation", GAME_VECTOR}:
            continue
        available = sensor_type != "step_detector" or detector
        sensors.append({"sensor_type": sensor_type, "available": available, "registered": available,
                        "status": "registered" if available else "unavailable",
                        "name": "SYNTHETIC correctness fixture", "vendor": "software test",
                        "sampling_period_us": periods[sensor_type], "max_report_latency_us": 0,
                        "event_count": sum(row[1] == sensor_type for row in rows)})
    metadata = {"schema_version": 1, "synthetic": True, "complete": True,
                "session_id": "SYNTHETIC-L-20-STEPS", "started_at_utc": "2026-10-15T00:00:00Z",
                "start_elapsed_realtime_ns": BASE_NS, "end_elapsed_realtime_ns": BASE_NS + 14_000_000_000,
                "duration_ns": 14_000_000_000, "time_base": "elapsed_realtime_ns",
                "phone_pose": "flat_screen_up_top_edge_forward", "coordinate_frame": "east_north_up_magnetic",
                "app_version": "0.1.0", "device": {"manufacturer": "SYNTHETIC", "model": "NO REAL DEVICE", "sdk_int": 35},
                "activity_recognition_granted": detector, "stop_reason": "synthetic_fixture",
                "ignored_pre_start_events": 0, "sensors": sensors,
                "csv_schema": {"columns": COLUMNS, "timestamp_unit": "nanoseconds",
                               "empty_values": "unused components",
                               "rotation_vector": "x,y,z,w[,heading_accuracy_rad]; w may be absent"},
                "fixture_description": "SOFTWARE TEST ONLY: ten north steps then ten east steps; not ML data or experimental evidence"}
    buffer = io.StringIO(newline="")
    writer = csv.writer(buffer, lineterminator="\n")
    writer.writerow(COLUMNS)
    writer.writerows(rows)
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    # Fixed member timestamps make regeneration byte-reproducible.
    with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        for name, text in [("sensors.csv", buffer.getvalue()), ("metadata.json", json.dumps(metadata, indent=2) + "\n")]:
            member = zipfile.ZipInfo(name, date_time=(2026, 10, 15, 0, 0, 0))
            member.compress_type = zipfile.ZIP_DEFLATED
            archive.writestr(member, text)
    return path


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=Path(__file__).parent / "fixtures/synthetic_l.zip")
    parser.add_argument("--without-step-detector", action="store_true")
    args = parser.parse_args()
    print(f"Created SYNTHETIC SOFTWARE TEST ONLY: {create_fixture(args.output, not args.without_step_detector)}")
