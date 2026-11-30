"""Score the Android startup-distance replay using GPS as a separate reference."""
import argparse
import hashlib
import json
from pathlib import Path
import sys

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from analysis.gps_compare import accepted_gps_fixes
from analysis.pdr import load_recording

LOOPS = {"6b8f2843", "fa28586b"}


def read_replay(path):
    tracks, lengths = {}, {}
    for line in path.read_text(encoding="utf-8-sig").splitlines():
        prefix, session, config, arm, *fields = line.split()
        key = session, config, arm
        if prefix == "WEIGHT_ARM":
            steps, inferred, distance, prefix_distance = fields
            lengths[key] = dict(steps=int(steps), inferred=int(inferred), distance_m=float(distance),
                                inferred_distance_m=float(prefix_distance))
        elif prefix == "WEIGHT_POINT":
            ns, east, north = fields
            tracks.setdefault(key, []).append((int(ns) / 1e9, float(east), float(north)))
    if not tracks or set(tracks) != set(lengths):
        raise ValueError("Incomplete replay. Retain the WEIGHT_ARM and WEIGHT_POINT lines from the Android test.")
    return tracks, lengths


def evaluate(paths, tracks, lengths):
    cases, plot = {}, {}
    for source in paths:
        recording = load_recording(source)
        session = recording.metadata["session_id"]
        short = session.split("-")[0]
        all_gps, indices, times, gps, _ = accepted_gps_fixes(recording)
        case = dict(session_id=session, input_sha256=hashlib.sha256(source.read_bytes()).hexdigest(),
                    recorded_config=recording.metadata["step_length"], known_loop=short in LOOPS,
                    gps_total=len(all_gps), gps_accepted=len(indices), gps_scored=len(indices) - 1,
                    gps_start_to_end_m=abs(gps[-1]), configurations={})
        for config in sorted({config for s, config, _ in tracks if s == session}):
            case_arms, plot_arms = {}, {}
            for arm in ("original", "full", "weighted"):
                key = session, config, arm
                t, east, north = np.array(tracks[key]).T
                trace = east + 1j * north
                predicted = np.interp(times, t, trace)
                residual = abs(predicted - predicted[0] - gps)
                case_arms[arm] = dict(lengths[key], imu_start_to_end_m=abs(trace[-1]),
                                      gps_rmse_m=float(np.sqrt(np.mean(residual[1:] ** 2))),
                                      gps_terminal_residual_m=residual[-1])
                plot_arms[arm] = trace - predicted[0]
            case["configurations"][config] = case_arms
            if short in LOOPS and config == ("fixed" if short == "6b8f2843" else "recorded"):
                plot[short] = gps, plot_arms
        if not case["configurations"]:
            raise ValueError(f"No replay for {short}.")
        cases[short] = case
    return cases, plot


def visualize(plot, output):
    fig, axes = plt.subplots(1, len(plot), figsize=(11.8, 5.6), layout="constrained")
    axes = np.atleast_1d(axes)
    colors = {"original": "#9a430d", "full": "#7852a6", "weighted": "#007e76"}
    titles = {"6b8f2843": "First loop · fixed 0.6836 m", "fa28586b": "Second loop · recorded 0.707 m"}
    labels = {"original": "Hardware only", "full": "0.6.3 full recovery", "weighted": "0.6.4 weighted recovery"}
    for ax, (short, (gps, arms)) in zip(axes, plot.items()):
        ax.plot(gps.real, gps.imag, color="#525966", alpha=.78, label="Phone GPS reference")
        for name, path in arms.items():
            ax.plot(path.real, path.imag, color=colors[name], label=labels[name])
            ax.scatter(path.real[-1], path.imag[-1], color=colors[name], marker="x", s=55)
        ax.scatter(0, 0, color="#161c26", s=26)
        ax.set(title=titles[short], xlabel="Local east (m)", ylabel="Local north (m)", aspect="equal")
        ax.grid(alpha=.2)
    axes[0].legend(loc="best", fontsize=8)
    fig.savefig(output, dpi=155)
    plt.close(fig)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("recordings", type=Path, nargs="+")
    args = parser.parse_args()
    output = Path(__file__).resolve().parent
    tracks, lengths = read_replay(output / "replay.txt")
    cases, plot = evaluate(args.recordings, tracks, lengths)
    (output / "report.json").write_text(json.dumps(cases, indent=2) + "\n", encoding="utf-8")
    if plot:
        visualize(plot, output / "loops.png")
    for short, case in cases.items():
        for config, arms in case["configurations"].items():
            print(short, config, f"{case['gps_scored']}/{case['gps_total']} GPS scored")
            for name, result in arms.items():
                print(" ", name,
                      f"steps {result['steps']} (+{result['inferred']}), inferred {result['inferred_distance_m']:.2f} m,"
                      f" IMU displacement {result['imu_start_to_end_m']:.2f} m,"
                      f" GPS RMSE {result['gps_rmse_m']:.2f} m, last GPS {result['gps_terminal_residual_m']:.2f} m")


if __name__ == "__main__":
    main()
