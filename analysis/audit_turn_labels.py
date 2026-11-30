"""Count GPS-derived candidates for independently labelled turn events."""

import argparse
import json
from pathlib import Path

import numpy as np

from .gps_compare import accepted_gps_fixes
from .pdr import RecordingError, load_recording


CLASSES = ("straight", "left", "right")
MAX_ACCURACY_M = 5.0
MAX_FIX_GAP_S = 2.5
SUPPORT_S = 9.0
INNER_S = 1.0
MIN_CHORD_M = 10.0
MAX_SUBCHORD_ERROR_DEG = 25.0
MIN_TURN_DEG = 45.0
MAX_TURN_DEG = 135.0
STRAIGHT_DEG = 15.0
MIN_TRAIN_EVENTS = 8
MIN_HOLDOUT_EVENTS = 4


def straight_chord(times, gps, start, stop):
    points = np.interp(np.linspace(start, stop, 4), times, gps)
    chord = points[-1] - points[0]
    parts = np.diff(points)
    if abs(chord) < MIN_CHORD_M or min(abs(parts)) < 2.0:
        return None
    if np.any(abs(np.angle(parts / chord, deg=True)) > MAX_SUBCHORD_ERROR_DEG):
        return None
    return chord


def find_events(times, gps):
    """Use a pair of GPS chords per candidate, with disjoint event supports."""
    turns, straight = [], []
    for center in range(int(np.ceil(times[0] + SUPPORT_S)), int(np.floor(times[-1] - SUPPORT_S)) + 1):
        start, stop = center - SUPPORT_S, center + SUPPORT_S
        lo = max(0, np.searchsorted(times, start, side="right") - 1)
        hi = min(len(times), np.searchsorted(times, stop, side="left") + 1)
        if np.max(np.diff(times[lo:hi]), initial=0.0) > MAX_FIX_GAP_S:
            continue
        before = straight_chord(times, gps, start, center - INNER_S)
        after = straight_chord(times, gps, center + INNER_S, stop)
        if before is None or after is None:
            continue
        angle = float(np.angle(after / before, deg=True))
        if MIN_TURN_DEG <= abs(angle) <= MAX_TURN_DEG:
            turns.append(("left" if angle > 0 else "right", center, angle))
        elif abs(angle) <= STRAIGHT_DEG:
            straight.append(("straight", center, angle))

    # Keep one event per support, preferring the strongest turn to nearby straight candidates.
    accepted = []
    strongest_first = sorted(turns, key=lambda event: -abs(event[2]))
    for label, center, angle in strongest_first + straight:
        if all(abs(center - event["center_s"]) >= 2 * SUPPORT_S for event in accepted):
            accepted.append(dict(label=label, center_s=center, gps_turn_ccw_deg=angle))
    return sorted(accepted, key=lambda event: event["center_s"])


def count_events(events):
    return {label: sum(event["label"] == label for event in events) for label in CLASSES}


def audit(paths):
    by_session, by_route = {}, {}
    for path in paths:
        record = load_recording(path)
        metadata = record.metadata
        session = metadata["session_id"]
        if metadata["synthetic"] or session in by_session:
            raise ValueError(f"Expected a distinct field recording: {path.name}")
        metadata_link = metadata.get("return_reference_session_id") or session
        marks = record.events[record.events.sensor_type == "annotation"]
        result = dict(group=metadata_link, preset=metadata.get("field_test"),
                      explicit_left=int((marks.annotation == "turn_left").sum()),
                      explicit_right=int((marks.annotation == "turn_right").sum()),
                      accepted_gps=0, candidates=[])
        by_session[session] = result
        if record.gps is None or record.gps.empty:
            result["gps_status"] = "not_recorded"
            continue
        try:
            _, kept, times, gps, _ = accepted_gps_fixes(record, max_accuracy_m=MAX_ACCURACY_M)
        except RecordingError as exc:
            result["gps_status"] = str(exc)
            continue
        result["gps_status"] = "accepted"
        result["accepted_gps"] = len(kept)
        result["candidates"] = find_events(times, gps)
        by_route.setdefault(metadata_link, []).extend(result["candidates"])

    holdouts = {}
    for group, test in by_route.items():
        train = [event for key, events in by_route.items() if key != group for event in events]
        train_counts, test_counts = count_events(train), count_events(test)
        holdouts[group] = dict(train=train_counts, holdout=test_counts, enough_counts=all(
            train_counts[label] >= MIN_TRAIN_EVENTS and test_counts[label] >= MIN_HOLDOUT_EVENTS
            for label in CLASSES))
    return dict(label_source="unconfirmed GPS trajectory candidates", by_session=by_session,
                totals=count_events([event for events in by_route.values() for event in events]),
                route_group_checks=holdouts)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("recordings", type=Path, nargs="+")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    report = audit(args.recordings)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, indent=2, allow_nan=False) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
