"""Summarize the frozen 0.6.5 garage replay in the recorded exit-relative frame."""
import argparse
import hashlib
import json
from pathlib import Path
import sys
from collections import Counter

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from analysis.pdr import load_recording


def parse_replay(path):
    tracks, stats, samples = {"out": [], "return": []}, {}, []
    reference = None
    for line in path.read_text(encoding="utf-8-sig").splitlines():
        if not line:
            continue
        tag, *fields = line.split("\t")
        if tag == "PATH":
            name, count, hardware, distance, height = fields
            stats[name] = dict(steps=int(count), hardware_steps=int(hardware),
                               distance_m=float(distance), end_height_m=float(height) if height != "null" else None)
        elif tag == "POINT":
            name, time, east, north = fields
            tracks[name].append((int(time) / 1e9, float(east), float(north)))
        elif tag == "REFERENCE":
            reference = dict(has_height=fields[0] == "true", length_m=float(fields[1]))
        elif tag == "NAV":
            time, count, skipped, progress, remaining, cross_track, near, status = fields
            samples.append(dict(t=float(time) / 1e9, steps=int(count), skipped=int(skipped), progress_m=float(progress),
                                remaining_m=float(remaining), cross_track_m=float(cross_track), near_car=near == "true",
                                status=status))
    if not reference or not samples or any(not points for points in tracks.values()):
        raise ValueError("Incomplete Android replay")
    return {label: np.array(path) for label, path in tracks.items()}, stats, reference, samples


def segment_compare(expected, actual):
    prefixes = [np.r_[0, np.cumsum(abs(np.diff(track)))] for track in (expected, actual)]
    meters = np.arange(0.0, min(p[-1] for p in prefixes) + 0.01, 15.0)
    exp_pos = np.interp(meters, prefixes[0], expected)
    act_pos = np.interp(meters, prefixes[1], actual)
    windows = []
    for i, (a, b) in enumerate(zip(np.diff(exp_pos), np.diff(act_pos))):
        windows.append(dict(start_m=meters[i], end_m=meters[i+1], reference_chord_m=abs(a), return_chord_m=abs(b),
                            return_minus_reference_clockwise_deg=float(-np.angle(b / a, deg=True))
                            if min(abs(a), abs(b)) >= 5 else None,
                            difference_at_end_m=abs(exp_pos[i+1] - act_pos[i+1])))
    return windows


def annotate(recording, trace):
    start = recording.metadata["start_elapsed_realtime_ns"]
    marks = recording.events[recording.events.sensor_type == "annotation"]
    rows = []
    for row in marks.itertuples():
        time = (int(row.timestamp_ns) - start) / 1e9
        i = max(0, np.searchsorted(trace[:, 0], time, side="right") - 1)
        rows.append(dict(label=row.annotation, seconds=time, steps=int(i)))
    return rows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("outbound", type=Path)
    parser.add_argument("return_recording", type=Path)
    args = parser.parse_args()
    output = Path(__file__).resolve().parent
    tracks, stats, reference, samples = parse_replay(output / "replay.tsv")
    recordings = [load_recording(path) for path in (args.outbound, args.return_recording)]
    for name, path, recording in zip(("out", "return"), (args.outbound, args.return_recording), recordings):
        meta = recording.metadata
        stats[name].update(id=meta["session_id"], input_sha256=hashlib.sha256(path.read_bytes()).hexdigest(),
                           duration_s=meta["duration_ns"] / 1e9, step_length_m=meta["step_length"]["fallback_m"],
                           gps_stream_present=recording.gps is not None, marks=annotate(recording, tracks[name]))
    outbound, returned = (trace[:, 1] + 1j * trace[:, 2] for trace in tracks.values())
    target = outbound[::-1] - outbound[-1]
    final = abs(returned[-1] - target[-1])
    disagreement = [sample for sample in samples if sample["status"].startswith("Route disagreement")]
    report = dict(
        sessions=stats, linked=recordings[1].metadata["return_reference_session_id"] == stats["out"]["id"],
        restart_gap_s=(recordings[1].metadata["start_elapsed_realtime_ns"]
                       - recordings[0].metadata["end_elapsed_realtime_ns"]) / 1e9,
        horizontal_return_endpoint_residual_m=final,
        pressure_height_closure_residual_m=stats["out"]["end_height_m"] + stats["return"]["end_height_m"],
        reference=reference, tick_count=len(samples), final_navigation_tick=samples[-1],
        near_car_ticks=sum(sample["near_car"] for sample in samples),
        navigation_status_counts=dict(Counter(sample["status"] for sample in samples)),
        first_disagreement=disagreement[0] if disagreement else None,
        distance_matched_windows=segment_compare(target, returned),
    )
    (output / "report.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")

    fig, ax = plt.subplots(figsize=(7.3, 6.3), layout="constrained")
    ax.plot(target.real, target.imag, color="#2253a5", label="Saved outbound IMU, reversed")
    ax.plot(returned.real, returned.imag, color="#a4481c", label="Return IMU estimate")
    ax.scatter([0], [0], c="#172030", label="Common exit origin", zorder=5)
    for trace, color in ((target, "#2253a5"), (returned, "#a4481c")):
        ax.scatter(trace[-1].real, trace[-1].imag, marker="x", c=color, s=85)
    if disagreement:
        i = np.searchsorted(tracks["return"][:, 0], disagreement[0]["t"], side="right") - 1
        point = returned[i]
        ax.scatter(point.real, point.imag, facecolors="none", edgecolors="#a4481c", s=95,
                   label=f"Progress stalls ({disagreement[0]['t']:.2f} s)")
    ax.set(title="Garage return · GPS off", xlabel="Local east (m)", ylabel="Local north (m)", aspect="equal")
    ax.grid(alpha=.23)
    ax.legend()
    fig.savefig(output / "garage.png", dpi=160)
    plt.close(fig)
    print(json.dumps({key: value for key, value in report.items() if key != "sessions"}, indent=2))


if __name__ == "__main__":
    main()
