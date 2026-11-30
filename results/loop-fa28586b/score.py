"""Score both Android replay arms against one reported closed loop and local GPS."""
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


def read_replay(source):
    tracks, arms = {}, {}
    for line in source.read_text(encoding="utf-8-sig").splitlines():
        prefix, name, *fields = line.split()
        if prefix == "LOOP_ARM":
            steps, distance, hardware, recovered, skipped, agrees = fields
            arms[name] = dict(steps=int(steps), path_m=float(distance), hardware_steps=int(hardware),
                              recovered_steps=int(recovered), live_skipped_steps=int(skipped),
                              live_matches_saved=agrees == "true")
        elif prefix == "LOOP_POINT":
            time, east, north = fields
            tracks.setdefault(name, []).append((int(time) / 1e9, float(east), float(north)))
    if set(tracks) != {"original", "startup"} or set(arms) != set(tracks):
        raise ValueError("Expected both original and startup Android replay arms.")
    return {name: np.array(points) for name, points in tracks.items()}, arms


def direction_windows(times, gps, predicted):
    rows = []
    for start in np.arange(times[0], times[-1] - 20, 20):
        low, high = [np.argmin(abs(times - t)) for t in (start, start + 20)]
        if abs(times[low] - start) > 1.5 or abs(times[high] - start - 20) > 1.5:
            continue
        actual, estimated = gps[high] - gps[low], predicted[high] - predicted[low]
        if abs(actual) >= 15 and abs(estimated) >= 5:
            rows.append(dict(start_s=times[low], end_s=times[high], gps_displacement_m=abs(actual),
                             imu_displacement_m=abs(estimated),
                             imu_minus_gps_clockwise_deg=-np.angle(estimated / actual, deg=True)))
    return rows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("recording", type=Path)
    parser.add_argument("--classes-jar", type=Path, required=True)
    args = parser.parse_args()
    output = Path(__file__).resolve().parent
    tracks, arms = read_replay(output / "replay.txt")
    recording = load_recording(args.recording)
    fixes, selected, gps_time, gps, accuracy = accepted_gps_fixes(recording)
    fig, ax = plt.subplots(figsize=(8.2, 6.8), layout="constrained")
    ax.plot(gps.real, gps.imag, color="#565d68", linewidth=2, label="Phone GPS reference")
    ax.scatter(gps.real[-1], gps.imag[-1], marker="x", color="#565d68", s=50)
    names = {"original": "0.6.2 · original", "startup": "0.6.3 · startup recovery"}
    colors = {"original": "#ac3908", "startup": "#007c73"}
    for name, path in tracks.items():
        steps, east, north = path.T
        position = east + 1j * north
        predicted = np.interp(gps_time, steps, position)
        predicted -= predicted[0]
        residual = abs(predicted - gps)
        if len(path) != arms[name]["steps"] + 1:
            raise ValueError(f"Reported trajectory length differs for {name}.")
        arms[name].update(
            first_step_s=steps[1], last_step_s=steps[-1], imu_loop_gap_m=abs(position[-1]),
            endpoint_east_m=position[-1].real, endpoint_north_m=position[-1].imag,
            gps_rmse_m=float(np.sqrt(np.mean(residual[1:] ** 2))), gps_endpoint_residual_m=residual[-1],
            direction_windows=direction_windows(gps_time, gps, predicted),
        )
        ax.plot(predicted.real, predicted.imag, color=colors[name], linewidth=1.9, label=names[name])
        ax.scatter(predicted.real[-1], predicted.imag[-1], color=colors[name], marker="x", s=70)
    ax.scatter(0, 0, color="#151b28", s=35, label="Alignment origin")
    ax.set(title="ParkBack · second same-place return", xlabel="Local east (m)", ylabel="Local north (m)", aspect="equal")
    ax.legend(fontsize=8)
    ax.grid(alpha=.22)
    fig.savefig(output / "loop.png", dpi=155)
    plt.close(fig)
    early_s, hardware_s = (arms[name]["first_step_s"] for name in ("startup", "original"))
    early_gps, hardware_gps = np.interp([early_s, hardware_s], gps_time, gps)
    shift = complex(arms["startup"]["endpoint_east_m"] - arms["original"]["endpoint_east_m"],
                    arms["startup"]["endpoint_north_m"] - arms["original"]["endpoint_north_m"])
    early_gps_delta = hardware_gps - early_gps
    early = dict(start_s=early_s, end_s=hardware_s, gps_displacement_m=abs(early_gps_delta),
                 imu_added_displacement_m=abs(shift),
                 imu_minus_gps_clockwise_deg=float(-np.angle(shift / early_gps_delta, deg=True))
                 if abs(early_gps_delta) > 0 and abs(shift) > 0 else None)
    metadata = recording.metadata
    report = dict(session_id=metadata["session_id"], recording_version=metadata["app_version"],
                  replay_version="0.6.3", duration_s=metadata["duration_ns"] / 1e9,
                  settings=metadata["step_length"], heading_offset_deg=metadata["imu_calibration"]["heading_offset_deg"],
                  input_sha256=hashlib.sha256(args.recording.read_bytes()).hexdigest(),
                  classes_sha256=hashlib.sha256(args.classes_jar.read_bytes()).hexdigest(),
                  gps_total=len(fixes), gps_accepted=len(selected), gps_scored=len(selected) - 1,
                  gps_first_s=gps_time[0], gps_last_s=gps_time[-1], gps_reported_accuracy_median_m=float(np.median(accuracy)),
                  gps_closure_m=abs(gps[-1]), startup_interval=early, arms=arms)
    (output / "report.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(f"GPS {len(selected)}/{len(fixes)} accepted, {len(selected) - 1} scored; closure {abs(gps[-1]):.2f} m")
    print(f"Startup {early_s:.2f}–{hardware_s:.2f} s; GPS displacement {abs(early_gps_delta):.2f} m; "
          f"added IMU displacement {abs(shift):.2f} m")
    for name, arm in arms.items():
        print(name, f"steps={arm['steps']}, recovered={arm['recovered_steps']}, first={arm['first_step_s']:.2f} s, "
                    f"path={arm['path_m']:.2f} m, closure={arm['imu_loop_gap_m']:.2f} m, GPS RMSE={arm['gps_rmse_m']:.2f} m, "
                    f"last-fix error={arm['gps_endpoint_residual_m']:.2f} m, live/saved match={arm['live_matches_saved']}")


if __name__ == "__main__":
    main()
