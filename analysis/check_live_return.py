"""Check the cues that ParkBack applied to the live return screen in a field recording."""

import argparse
from collections import Counter
import json
from pathlib import Path

from .pdr import RecordingError, load_recording


PREFIX = "nav_ui:"
CUES = {"paused", "recovered", "recovered_disagreement", "disagreement", "near_car", "up", "down",
        "direction_unavailable", "turn_around", "right", "left", "continue", "preview_paused"}


def check_return(outbound, returned):
    saved, back = outbound.metadata, returned.metadata
    if not saved.get("session_id") or saved["session_id"] != back.get("return_reference_session_id"):
        raise RecordingError("Use the G-out ZIP linked by this G-return recording")
    marks = returned.events[returned.events.sensor_type == "annotation"]
    state_rows = marks[marks.annotation.str.startswith(PREFIX)]
    info = back.get("navigation_ui_trace")
    origin, stop = (back[f"{name}_elapsed_realtime_ns"] for name in ("start", "end"))
    arrival = marks.loc[marks.annotation == "stationary", "timestamp_ns"].tolist()
    arrival = int(arrival[-1]) if arrival else None
    report = dict(outbound=saved["session_id"], returned=back.get("session_id"),
                  recording_version=back.get("app_version"), synthetic=saved["synthetic"] or back["synthetic"],
                  garage_presets=saved.get("field_test") == "G-out" and back.get("field_test") == "G-return",
                  gps_stream_present="gps" in saved or "gps" in back,
                  arrival_mark_s=(arrival - origin) / 1e9 if arrival is not None else None)
    if info is None:
        if not state_rows.empty:
            raise RecordingError("UI cue rows lack navigation_ui_trace metadata")
        return report | {"status": "ui_trace_absent"}
    if not isinstance(info, dict) or info.get("schema_version") != 1 or info.get("source") != "android_return_ui_updates":
        raise RecordingError("Unsupported navigation_ui_trace metadata")
    if not report["garage_presets"]:
        raise RecordingError("Live UI tracing requires linked G-out and G-return presets")
    updates, transitions = (info.get(name) for name in ("update_count", "transition_count"))
    first, last = (info.get(name) for name in ("first_update_ns", "last_update_ns"))
    if (type(updates) is not int or type(transitions) is not int
            or not updates >= transitions >= 0 or transitions != len(state_rows)):
        raise RecordingError("UI trace counts disagree with its annotation rows")
    if not updates:
        if first is not None or last is not None:
            raise RecordingError("An empty UI trace cannot contain update bounds")
        return report | {"status": "no_ui_updates"}

    if type(first) is not int or type(last) is not int or not origin <= first <= last <= stop or not transitions:
        raise RecordingError("Invalid UI trace bounds or missing initial cue")
    events = [(int(row.timestamp_ns), row.annotation.removeprefix(PREFIX)) for row in state_rows.itertuples()]
    if (events[0][0] != first or events[-1][0] > last or any(cue not in CUES for _, cue in events)
            or any(a[1] == b[1] for a, b in zip(events, events[1:]))):
        raise RecordingError("UI transitions contain invalid or repeated states")

    intervals = [(start, events[index + 1][0] if index + 1 < len(events) else last, cue)
                 for index, (start, cue) in enumerate(events)]

    def cue_at(time):
        if not first <= time <= last:
            return None
        return next(cue for start, cue in reversed(events) if start <= time)

    near = [time for time, cue in events if cue == "near_car"]
    at_arrival = cue_at(arrival) if arrival is not None else None
    turns = []
    for row in marks[marks.annotation.isin(["turn_left", "turn_right"])].itertuples():
        time = int(row.timestamp_ns)
        cue = cue_at(time)
        turns.append(dict(mark_s=(time - origin) / 1e9, observed=row.annotation.removeprefix("turn_"),
                          cue_at_mark=cue))
    return report | dict(status="ui_trace_present", ui_updates=updates, cue_transitions=transitions,
                         first_ui_update_s=(first - origin) / 1e9, last_ui_update_s=(last - origin) / 1e9,
                         transition_counts=dict(Counter(cue for _, cue in events)),
                         near_car_onsets_s=[(time - origin) / 1e9 for time in near],
                         near_car_onsets_before_arrival=(sum(time < arrival for time in near)
                                                       if arrival is not None and first <= arrival <= last else None),
                         cue_at_arrival=at_arrival, observed_turn_marks=turns,
                         cue_intervals=[dict(cue=cue, start_s=(start - origin) / 1e9, end_s=(end - origin) / 1e9)
                                        for start, end, cue in intervals])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("outbound", type=Path)
    parser.add_argument("returned", type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    try:
        report = check_return(load_recording(args.outbound), load_recording(args.returned))
    except RecordingError as exc:
        parser.error(str(exc))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    print(report["status"])


if __name__ == "__main__":
    main()
