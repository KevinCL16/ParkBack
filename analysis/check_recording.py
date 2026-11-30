"""Automated consistency checks; reports signal agreement, never ground-truth accuracy."""
import argparse
import hashlib
import json
from pathlib import Path
import sys

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np
from scipy.spatial.transform import Rotation

if __package__:
    from .pdr import RecordingError, load_recording, detect_steps, rotation_headings
    from .height import relative_height, reverse_reference
else:
    from pdr import RecordingError, load_recording, detect_steps, rotation_headings
    from height import relative_height, reverse_reference


def heading_consistency(recording):
    """Compare RV heading change to measured gyro angular velocity, in the same clock.

    The RV already fuses IMU signals: agreement is NOT an independent heading truth.
    Project omega into world ENU and differentiate atan2(forward_east,forward_north).
    """
    gyro = recording.events[recording.events.sensor_type == "gyroscope"]
    rv = recording.events[recording.events.sensor_type == "rotation_vector"]
    if len(gyro) < 2 or len(rv) < 2:
        return {"available": False, "reason": "Needs gyroscope and rotation streams"}
    try:
        times, headings = rotation_headings(recording.events)
    except RecordingError as error:
        return {"available": False, "reason": str(error)}
    overlap = (times >= gyro.timestamp_ns.iloc[0]) & (times <= gyro.timestamp_ns.iloc[-1])
    rv = rv.loc[overlap]
    times, headings = times[overlap], headings[overlap]
    if len(times) < 2:
        return {"available": False, "reason": "No synchronized overlap"}
    xyz = rv[["value_0", "value_1", "value_2"]].to_numpy()
    w = rv.value_3.to_numpy().copy()
    missing = rv.value_count.to_numpy() == 3
    w[missing] = np.sqrt(np.maximum(0, 1 - np.sum(xyz[missing] ** 2, axis=1)))
    rotation = Rotation.from_quat(np.column_stack([xyz, w]))
    relative_times = (times - times[0]).astype(float) / 1e9
    gyro_times = (gyro.timestamp_ns.to_numpy() - times[0]).astype(float) / 1e9
    rates = np.column_stack([np.interp(relative_times, gyro_times, gyro[column])
                             for column in ["value_0", "value_1", "value_2"]])
    omega = rotation.apply(rates)
    forward = rotation.apply(np.tile([0., 1., 0.], (len(rv), 1)))
    east, north, up = forward.T
    heading_rate = -omega[:, 2] + up * (north * omega[:, 1] + east * omega[:, 0]) / (east ** 2 + north ** 2)
    dt = np.diff(relative_times)
    indices = np.searchsorted(gyro_times, relative_times).clip(1, len(gyro_times) - 1)
    gaps = gyro_times[indices] - gyro_times[indices - 1]
    valid = (dt <= .1) & (gaps[:-1] <= .1) & (gaps[1:] <= .1)
    observed = np.diff(np.unwrap(headings))
    predicted = (heading_rate[:-1] + heading_rate[1:]) * dt / 2
    residual_deg = np.degrees(observed[valid] - predicted[valid])
    bins = np.floor(relative_times[:-1][valid]).astype(int)
    per_second = np.bincount(bins, weights=residual_deg)[np.bincount(bins) > 0] if len(bins) else np.array([])
    return {"available": bool(len(residual_deg)), "continuous_overlap_s": float(dt[valid].sum()),
            "max_interpolation_gap_s": .1,
            "rotation_heading_change_deg": float(np.degrees(observed[valid].sum())),
            "gyro_predicted_heading_change_deg": float(np.degrees(predicted[valid].sum())),
            "net_difference_deg": float(residual_deg.sum()),
            "one_second_residual_rms_deg": float(np.sqrt(np.mean(per_second ** 2))) if len(per_second) else None,
            "interpretation": "Internal cross-signal consistency only; RV fusion uses IMU, so this is not independent angular accuracy"}


def inspect(recording):
    detector = recording.events[recording.events.sensor_type == "step_detector"]
    step_check = {"detector_events": len(detector), "accelerometer_peaks": None,
                  "interpretation": "Agreement is not true step count; neither method is ground truth"}
    step_check["detector_registered"] = next(sensor["registered"] for sensor in recording.metadata["sensors"] if sensor["sensor_type"] == "step_detector")
    try:
        peaks, _ = detect_steps(recording, mode="accelerometer", prominence=.8)
        step_check["accelerometer_peaks"] = len(peaks)
        step_check["peak_minus_detector_count"] = len(peaks) - len(detector)
        step_check["absolute_difference_fraction_of_detector"] = abs(len(peaks) - len(detector)) / len(detector) if len(detector) else None
    except RecordingError as error:
        step_check["accelerometer_unavailable_reason"] = str(error)
    streams = {}
    for kind, group in recording.events.groupby("sensor_type"):
        intervals = np.diff(group.timestamp_ns.to_numpy()) / 1e9
        streams[kind] = {"count": len(group), "max_gap_s": float(intervals.max()) if len(intervals) else None,
                         "unreliable_accuracy_rows": int((group.accuracy <= 0).sum()) if kind != "annotation" else 0}
    return {"check_version": "consistency_v1", "schema_valid": True,
            "synthetic": recording.metadata["synthetic"], "session_id": recording.metadata.get("session_id"),
            "ground_truth_accuracy": "NOT MEASURED", "streams": streams, "step_agreement": step_check,
            "heading_agreement": heading_consistency(recording),
            "parameters": {"accelerometer_peak_prominence_m_s2": .8, "heading_interpolation_gap_s": .1,
                           "height_baseline_s": 3, "height_tau_s": 1, "height_gap_s": 2}}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("recording", type=Path)
    parser.add_argument("--output", type=Path, default=Path("results/check"))
    args = parser.parse_args(argv)
    try:
        recording = load_recording(args.recording)
        report = inspect(recording)
        report["input_sha256"] = hashlib.sha256(args.recording.read_bytes()).hexdigest()
        height, report["relative_height"] = relative_height(recording)
        reverse = reverse_reference(height)
        args.output.mkdir(parents=True, exist_ok=True)
        height.to_csv(args.output / "height_profile.csv", index=False)
        reverse.to_csv(args.output / "reverse_height_reference.csv", index=False)
        (args.output / "check_report.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        if len(height):
            fig, axes = plt.subplots(2, 1, figsize=(8, 6), constrained_layout=True)
            for ax, frame, x, title in [(axes[0], height, "elapsed_s", "Recorded relative barometric height"),
                                       (axes[1], reverse, "reverse_elapsed_s", "Same recorded heights in reverse order")]:
                group = frame.break_before.cumsum()
                for _, segment in frame.groupby(group):
                    ax.plot(segment[x], segment.relative_height_m)
                ax.set(title=title, xlabel="Elapsed seconds (return pacing may differ)", ylabel="Relative height (m)")
                ax.grid(True, alpha=.3)
            fig.suptitle("SYNTHETIC software check only" if report["synthetic"] else "Barometric estimate — no floor height or accuracy claim")
            fig.savefig(args.output / "height_profile.png", dpi=150)
            plt.close(fig)
        print(json.dumps({key: report[key] for key in ["schema_valid", "ground_truth_accuracy", "step_agreement", "heading_agreement", "relative_height"]}, indent=2))
        print(f"Saved checks and height profiles in {args.output.resolve()}")
        return 0
    except (RecordingError, OSError, ValueError) as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
