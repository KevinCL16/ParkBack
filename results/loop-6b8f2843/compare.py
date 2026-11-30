"""Evaluate Kotlin startup-step replay against time-matched GPS and a known closed loop."""
import argparse
from hashlib import sha256
import json
from pathlib import Path
import sys
from xml.etree import ElementTree

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from analysis.gps_compare import accepted_gps_fixes
from analysis.pdr import load_recording


def kotlin_replays(test_output):
    output = (ElementTree.parse(test_output).getroot().findtext("system-out", default="")
              if test_output.suffix == ".xml" else test_output.read_text(encoding="utf-8"))
    paths, summaries = {}, {}
    for line in output.splitlines():
        fields = line.split()
        if fields and fields[0] == "LOOP_ARM":
            _, name, count, rebuilt, live = fields
            summaries[name] = {"steps": int(count), "distance_m": float(rebuilt), "live_distance_m": float(live)}
        elif fields and fields[0] == "LOOP_POINT":
            _, name, elapsed_ns, east, north = fields
            paths.setdefault(name, []).append([int(elapsed_ns) / 1e9, float(east), float(north)])
    if set(paths) != {"original", "startup", "fixed", "fixed_startup"}:
        raise ValueError("Run startupRecoveryReplaysDevelopmentLoopWhenProvided before scoring.")
    return {name: np.array(trace) for name, trace in paths.items()}, summaries


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("recording", type=Path)
    parser.add_argument("test_output", type=Path, help="Gradle JUnit XML or preserved LOOP_* lines from it")
    args = parser.parse_args()
    output = Path(__file__).resolve().parent
    recording = load_recording(args.recording)
    paths, metrics = kotlin_replays(args.test_output)
    fixes, indices, times, gps, accuracy = accepted_gps_fixes(recording)
    before_walking = (times >= times[0] + 3) & (times < paths["startup"][1, 0])
    if np.count_nonzero(before_walking) < 3:
        raise ValueError("Too few fixes for this loop's pre-walk GPS stability check.")
    settled_origin = np.median(gps.real[before_walking]) + 1j * np.median(gps.imag[before_walking])
    early_jump_idx = np.argmax(abs(np.diff(gps[:np.searchsorted(times, paths["startup"][1, 0])])))
    report = {
        "input_sha256": sha256(args.recording.read_bytes()).hexdigest(),
        "session_id": recording.metadata["session_id"],
        "app_version": recording.metadata["app_version"],
        "duration_s": recording.metadata["duration_ns"] / 1e9,
        "gps_fixes_total": len(fixes), "gps_fixes_used": len(indices), "gps_fixes_scored_first_origin": len(indices) - 1,
        "gps_median_reported_horizontal_accuracy_m": float(np.median(accuracy)),
        "gps_first_to_last_m": abs(gps[-1]),
        "gps_largest_fix_jump_before_movement_m": abs(gps[early_jump_idx+1] - gps[early_jump_idx]),
        "gps_largest_fix_jump_to_s": times[early_jump_idx+1],
        "gps_settled_origin_to_last_m": abs(gps[-1] - settled_origin),
        "gps_fixes_in_settled_origin": int(np.count_nonzero(before_walking)),
        "gps_fixes_scored_settled_origin": int(np.count_nonzero(times >= paths["startup"][1, 0])),
        "arms": metrics,
    }
    colors = {"original": "#ad3907", "startup": "#007e6d", "fixed_startup": "#204fab"}
    labels = {"original": "0.6.2 recorded settings", "startup": "Startup recovery, recorded step length",
              "fixed_startup": "Startup recovery + 0.6836 m/step"}
    fig, ax = plt.subplots(figsize=(8, 7), layout="constrained")
    ax.plot(gps.real, gps.imag, color="#586173", linewidth=2, alpha=.75, label="Phone GPS reference")
    moving = times >= paths["startup"][1, 0]
    for name, trace in paths.items():
        position = trace[:, 1] + 1j * trace[:, 2]
        predicted = np.interp(times, trace[:, 0], position)
        error = abs(predicted - predicted[0] - gps)
        settled_error = abs(predicted[moving] - (gps[moving] - settled_origin))
        metrics[name].update(first_step_s=trace[1, 0], imu_loop_gap_m=abs(position[-1]),
                             gps_rmse_first_fix_m=float(np.sqrt(np.mean(error[1:]**2))),
                             gps_last_fix_error_m=error[-1],
                             gps_rmse_settled_origin_m=float(np.sqrt(np.mean(settled_error**2))))
        if name in colors:
            ax.plot(position.real, position.imag, color=colors[name], label=labels[name])
            ax.scatter(position.real[-1], position.imag[-1], color=colors[name], marker="x", s=70)
    ax.scatter(0, 0, color="#151b28", s=50, label="Common origin · crosses mark IMU endpoints")
    ax.set(title="ParkBack · same-place return replay", xlabel="Local east (m)", ylabel="Local north (m)", aspect="equal")
    ax.legend(loc="best", fontsize=8)
    ax.grid(alpha=.22)
    fig.savefig(output / "loop.png", dpi=160)
    plt.close(fig)
    (output / "report.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
