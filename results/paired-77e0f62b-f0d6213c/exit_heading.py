"""Inspect the last 15 seconds of outbound and first 15 seconds of the linked return."""

import argparse
import json
from pathlib import Path
import sys

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np
import pandas as pd
from scipy.integrate import cumulative_trapezoid
from scipy.spatial.transform import Rotation

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from analysis.pdr import load_recording, rotation_headings


def degrees_180(angle):
    return (angle + 180) % 360 - 180


def summarize(values):
    return {key: float(np.quantile(values, p)) for key, p in (("p10", .1), ("median", .5), ("p90", .9))}


def inspect_window(recording, is_return):
    m = recording.metadata
    origin = m["start_elapsed_realtime_ns"] if is_return else m["end_elapsed_realtime_ns"]
    lower, upper = (0, 15) if is_return else (-15, 0)
    events = recording.events

    def stream(kind):
        return events[events.sensor_type == kind]

    def seconds(samples):
        return (samples.timestamp_ns.to_numpy(dtype=np.int64) - origin) / 1e9

    def xyz(samples):
        return samples[["value_0", "value_1", "value_2"]].to_numpy()

    times_ns, headings = rotation_headings(events)
    times = (times_ns - origin) / 1e9
    rv = stream("rotation_vector")
    gyro, magnet = stream("gyroscope"), stream("magnetometer")
    gyro_time, mag_time = seconds(gyro), seconds(magnet)
    keep = (times >= max(lower, gyro_time[0], mag_time[0])) & (times <= min(upper, gyro_time[-1], mag_time[-1]))
    times, rv = times[keep], rv.loc[keep]
    quat_xyz = xyz(rv)
    w = rv.value_3.to_numpy().copy()
    missing = rv.value_count.to_numpy() == 3
    w[missing] = np.sqrt(np.maximum(0, 1 - np.sum(quat_xyz[missing] ** 2, axis=1)))
    rotation = Rotation.from_quat(np.column_stack([quat_xyz, w]))
    heading = np.degrees(np.unwrap(headings[keep]))

    def interpolate(sample_times, values):
        left = np.searchsorted(sample_times, times).clip(1, len(sample_times) - 1) - 1
        assert np.max(sample_times[left + 1] - sample_times[left]) <= .1
        return np.column_stack([np.interp(times, sample_times, column) for column in values.T])

    assert np.max(np.diff(times)) <= .1
    rates = interpolate(gyro_time, xyz(gyro))
    field = interpolate(mag_time, xyz(magnet))
    forward = rotation.apply([0., 1., 0.])
    east, north, vertical = forward.T
    omega = rotation.apply(rates)
    # Differentiate the azimuth of the phone's top edge. Do not treat device Z as world Up.
    rate = -omega[:, 2] + vertical * (north * omega[:, 1] + east * omega[:, 0]) / (east**2 + north**2)
    integrated = np.degrees(cumulative_trapezoid(rate, times, initial=0))
    field_world = rotation.apply(field)
    field_azimuth = np.degrees(np.arctan2(field_world[:, 0], field_world[:, 1]))
    screen_up = rotation.apply([0., 0., 1.])[:, 2]
    tilt = np.degrees(np.arccos(np.clip(screen_up, -1, 1)))
    frame = pd.DataFrame({
        "seconds_relative_to_recording_boundary": times,
        "fused_heading_deg_unwrapped": heading,
        "gyro_heading_deg_initial_fused_anchor": heading[0] + integrated,
        "fused_minus_gyro_change_deg": heading - heading[0] - integrated,
        "magnetic_field_norm_ut": np.linalg.norm(field, axis=1),
        "field_horizontal_norm_ut": np.linalg.norm(field_world[:, :2], axis=1),
        "raw_field_bearing_in_fused_frame_deg": field_azimuth,
        "screen_tilt_from_flat_deg": tilt,
        "gyro_rate_norm_deg_s": np.linalg.norm(np.degrees(rates), axis=1),
    })
    steps = seconds(stream("step_detector"))
    steps = steps[:10] if is_return else steps[-10:]
    assert steps[0] >= times[0] and steps[-1] <= times[-1]
    step_frame = pd.DataFrame({"step_in_chronological_window": np.arange(1, 11),
                               "seconds_relative_to_recording_boundary": steps})
    for column in frame.columns[1:]:
        values = frame[column]
        if column == "raw_field_bearing_in_fused_frame_deg":
            values = np.degrees(np.unwrap(np.radians(values)))
        step_frame[column] = np.interp(steps, times, values)

    def between(start, end):
        change = lambda values: float(np.diff(np.interp([start, end], times, values))[0])
        mask = (times >= start) & (times <= end)
        return {"start_s": float(start), "end_s": float(end),
                "fused_change_deg": change(heading), "gyro_change_deg": change(integrated),
                "fused_minus_gyro_change_deg": change(heading - integrated),
                "magnetic_field_norm_ut": summarize(frame.magnetic_field_norm_ut[mask]),
                "field_horizontal_norm_ut": summarize(frame.field_horizontal_norm_ut[mask]),
                "raw_field_bearing_in_fused_frame_deg": summarize(field_azimuth[mask]),
                "screen_tilt_from_flat_deg": summarize(tilt[mask])}

    return frame, step_frame, {
        "session_id": m["session_id"],
        "full_window": between(times[0], times[-1]),
        "ten_step_span": between(steps[0], steps[-1]),
        "initial_five_seconds": between(times[0], times[0] + 5),
        "step_free_boundary": between(times[0], steps[0]) if is_return else between(steps[-1], times[-1]),
        "fused_step_headings_deg": (step_frame.fused_heading_deg_unwrapped % 360).round(2).tolist(),
        "fused_heading_accuracy_field_rad_range": [float(rv.value_4.min()), float(rv.value_4.max())],
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("outbound", type=Path)
    parser.add_argument("returning", type=Path)
    args = parser.parse_args()
    outbound, returning = load_recording(args.outbound), load_recording(args.returning)
    assert returning.metadata["return_reference_session_id"] == outbound.metadata["session_id"]
    output = Path(__file__).resolve().parent
    summary = {}
    fig, axes = plt.subplots(3, 2, figsize=(11, 8), layout="constrained", sharex="col")
    for i, (label, recording) in enumerate((("outbound", outbound), ("return", returning))):
        samples, steps, summary[label] = inspect_window(recording, is_return=i == 1)
        samples.to_csv(output / f"exit_{label}_signals.csv", index=False)
        steps.to_csv(output / f"exit_{label}_steps.csv", index=False)
        ts = samples.iloc[:, 0]
        axes[0, i].plot(ts, samples.fused_heading_deg_unwrapped, label="Rotation Vector")
        axes[0, i].plot(ts, samples.gyro_heading_deg_initial_fused_anchor, "--", label="Gyro + window start")
        axes[0, i].scatter(steps.iloc[:, 1], steps.fused_heading_deg_unwrapped,
                           color="#d95a31", s=15, zorder=3, label="10 detected steps")
        axes[0, i].set(title="Outbound · last 15 seconds" if i == 0 else "Return · first 15 seconds",
                       ylabel="Phone heading (deg)")
        axes[0, i].legend(fontsize=8)
        axes[1, i].plot(ts, samples.magnetic_field_norm_ut, label="Total field")
        axes[1, i].plot(ts, samples.field_horizontal_norm_ut, label="Horizontal component")
        axes[1, i].set(ylabel="Magnetic field (µT)")
        axes[1, i].legend(fontsize=8)
        axes[2, i].plot(ts, samples.screen_tilt_from_flat_deg, color="#596060")
        axes[2, i].set(ylabel="Screen tilt from flat (deg)", xlabel="Seconds relative to outbound stop" if i == 0
                       else "Seconds relative to return start")
        for ax in axes[:, i]:
            ax.grid(alpha=.22)
    fig.savefig(output / "exit_heading.png", dpi=155)
    plt.close(fig)
    (output / "exit_heading.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
    for leg, metrics in summary.items():
        print(leg, json.dumps(metrics, ensure_ascii=False))


if __name__ == "__main__":
    main()
