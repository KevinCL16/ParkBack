"""Frozen gyro-first heading prototype, with GPS used only by the scorer."""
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

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from analysis.gps_compare import accepted_gps_fixes
from analysis.pdr import load_recording, rotation_headings, synchronize_headings

MAX_INNOVATION_RAD = np.deg2rad(25)
MAX_MAG_CHANGE = 0.20
RECOVERY_S = 2.0
YAW_TAU_S = 6.0


def stream(recording, sensor, origin):
    data = recording.events[recording.events.sensor_type == sensor]
    return (data.timestamp_ns.to_numpy() - origin) / 1e9, data[["value_0", "value_1", "value_2"]].to_numpy()


def prior_index(source, query):
    return np.clip(np.searchsorted(source, query, side="right") - 1, 0, len(source) - 1)


def gyro_heading(recording):
    origin = recording.metadata["start_elapsed_realtime_ns"]
    ns, reference = rotation_headings(recording.events)
    time = (ns - origin) / 1e9
    gyro_t, gyro = stream(recording, "gyroscope", origin)
    accel_t, accel = stream(recording, "accelerometer", origin)
    mag_t, mag = stream(recording, "magnetometer", origin)
    still_g = gyro_t < 3.0
    still_a = accel_t < 3.0
    stationary = still_g.sum() >= 30 and still_a.sum() >= 30
    if stationary:
        stationary = (np.percentile(np.linalg.norm(gyro[still_g], axis=1), 90) <= np.deg2rad(3)
                      and np.std(np.linalg.norm(accel[still_a], axis=1)) <= .25)
    bias = np.median(gyro[still_g], axis=0) if stationary else np.zeros(3)
    g = prior_index(gyro_t, time)
    m = prior_index(mag_t, time)
    mag_norm = np.linalg.norm(mag[m], axis=1)
    q = recording.events[recording.events.sensor_type == "rotation_vector"]
    xyz = q[["value_0", "value_1", "value_2"]].to_numpy()
    w = q.value_3.to_numpy()
    w = np.where(np.isfinite(w), w, np.sqrt(np.maximum(0, 1 - np.sum(xyz * xyz, axis=1))))
    attitude = Rotation.from_quat(np.column_stack((xyz, w)))
    forward = attitude.apply(np.broadcast_to([0., 1., 0.], xyz.shape))
    forward_change = np.cross(attitude.apply(gyro[g] - bias), forward)
    rate = (forward[:, 1] * forward_change[:, 0] - forward[:, 0] * forward_change[:, 1]) / (
        forward[:, 0] ** 2 + forward[:, 1] ** 2)
    estimate = reference.copy()
    healthy_for, gated, gaps = 0.0, 0, 0
    mag_ref = mag_norm[0]
    for i in range(1, len(time)):
        dt = time[i] - time[i - 1]
        if time[i] < 3.0:
            mag_ref += min(1.0, dt / 8) * (mag_norm[i] - mag_ref)
            continue
        if dt > .15 or not 0 <= time[i] - gyro_t[g[i]] <= .10:
            healthy_for = 0.0
            gaps += 1
            continue
        predicted = estimate[i - 1] + rate[i - 1] * dt
        delta = (reference[i] - predicted + np.pi) % (2 * np.pi) - np.pi
        field_change = abs(mag_norm[i] - mag_ref) / max(mag_ref, 1)
        mag_ref += min(1.0, dt / 8) * (mag_norm[i] - mag_ref)
        good = (0 <= time[i] - mag_t[m[i]] <= .15 and field_change <= MAX_MAG_CHANGE
                and abs(delta) <= MAX_INNOVATION_RAD)
        healthy_for = healthy_for + dt if good else 0.0
        estimate[i] = predicted + (min(1.0, dt / YAW_TAU_S) * delta if healthy_for >= RECOVERY_S else 0.)
        gated += healthy_for < RECOVERY_S
    return ns, estimate, dict(stationary_bias_used=bool(stationary), magnetometer_gated_samples=int(gated),
                              gap_resets=gaps, rotation_samples=len(ns))


def load_tracks(path):
    tracks = {}
    for line in path.read_text(encoding="utf-8-sig").splitlines():
        session, t, east, north, length = line.split("\t")
        tracks.setdefault(session, []).append((int(t), float(east), float(north), float(length)))
    return tracks


def errors(gps, trace, pts_t, gps_t, anchor, first, last, displacements=None):
    pred = np.interp(gps_t, pts_t, trace)
    pred -= np.interp(first, pts_t, trace)
    score = (gps_t >= first) & (gps_t <= last)
    error = abs(pred[score] - (gps[score] - anchor))
    windows = []
    for t in np.arange(first, last - 20.0, 20.0):
        i, j = [np.argmin(abs(gps_t - edge)) for edge in (t, t + 20.0)]
        a, b = gps[j] - gps[i], pred[j] - pred[i]
        if abs(a) >= 15 and abs(b) >= 5 and abs(gps_t[i] - t) <= 1.5 and abs(gps_t[j] - t - 20) <= 1.5:
            start, end = float(gps_t[i]), float(gps_t[j])
            windows.append(dict(start_s=start, end_s=end, signed_bearing_error_deg=float(-np.angle(b / a, deg=True))))
            if displacements is not None:
                displacements.append(dict(start_s=start, end_s=end, gps_chord_m=float(abs(a)),
                                          imu_chord_m=float(abs(b)), vector_error_m=float(abs(b - a)),
                                          chord_length_error_m=float(abs(abs(b) - abs(a)))))
    return dict(imu_start_end_m=abs(trace[-1] - trace[0]), gps_rmse_m=float(np.sqrt(np.mean(error**2))),
                gps_scored=int(score.sum()), gps_final_residual_m=float(error[-1]),
                windows=windows), trace - np.interp(first, pts_t, trace)


def main():
    folder = Path(__file__).resolve().parent
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("recordings", type=Path, nargs="+")
    parser.add_argument("--baseline", type=Path, default=folder / "baseline.tsv")
    parser.add_argument("--output", type=Path, default=folder)
    parser.add_argument("--displacement-report", type=Path)
    args = parser.parse_args()
    tracks = load_tracks(args.baseline)
    summaries, plots, displacement_reports = {}, {}, {}
    for source in args.recordings:
        recording = load_recording(source)
        meta = recording.metadata
        origin = meta["start_elapsed_realtime_ns"]
        short = meta["session_id"].split("-")[0]
        rows = tracks[meta["session_id"]]
        timestamps = np.array([row[0] for row in rows], dtype=np.int64)
        east, north, lengths = np.array([row[1:] for row in rows]).T
        base_trace = east + 1j * north
        imu_time = (timestamps - origin) / 1e9
        heading_ns, yaw, diagnostics = gyro_heading(recording)
        at_steps = synchronize_headings(timestamps[1:], heading_ns, yaw)
        candidate = np.r_[0, np.cumsum(lengths[1:] * (np.sin(at_steps) + 1j * np.cos(at_steps)))]
        fixes, indices, gps_t, gps, accuracy = accepted_gps_fixes(recording)
        marks = recording.events[recording.events.sensor_type == "annotation"]
        manual = {label: [(int(t) - origin) / 1e9 for t in marks.loc[marks.annotation == label, "timestamp_ns"]]
                  for label in ("walking", "stationary", "waypoint", "turn_left", "turn_right")}
        if not manual["walking"] or not manual["stationary"]:
            raise ValueError(f"{short}: missing walk/arrival marks required by this score")
        first, last = manual["walking"][0], manual["stationary"][-1]
        anchor_indices = np.flatnonzero(gps_t < first)[-3:]
        if len(anchor_indices) != 3:
            raise ValueError(f"{short}: fewer than three GPS fixes before walking")
        anchor = np.median(gps[anchor_indices].real) + 1j * np.median(gps[anchor_indices].imag)
        duration = meta["duration_ns"] / 1e9
        base_windows, fused_windows = ([], []) if args.displacement_report else (None, None)
        base, base_aligned = errors(gps, base_trace, imu_time, gps_t, anchor, first, last, base_windows)
        fused, fused_aligned = errors(gps, candidate, imu_time, gps_t, anchor, first, last, fused_windows)
        if args.displacement_report:
            arms = {"original": base_windows, "candidate": fused_windows}
            timings = [{(row["start_s"], row["end_s"]) for row in rows} for rows in arms.values()]
            common = set.intersection(*timings)
            comparison = {}
            for arm, rows in arms.items():
                kept = [row for row in rows if (row["start_s"], row["end_s"]) in common]
                vector = np.array([row["vector_error_m"] for row in kept])
                distance = [row["chord_length_error_m"] for row in kept]
                comparison[arm] = dict(eligible_windows=len(rows), matched_windows=kept,
                                       vector_rmse_m=float(np.sqrt(np.mean(vector**2))) if kept else None,
                                       chord_length_mae_m=float(np.mean(distance)) if kept else None)
            displacement_reports[short] = dict(preset=meta["field_test"], matched_windows=len(common), **comparison)
        reports = dict(recording_version=meta["app_version"], preset=meta["field_test"], duration_s=duration,
                       input_sha256=hashlib.sha256(source.read_bytes()).hexdigest(),
                       last_recorded_step_length_m=meta["step_length"]["fallback_m"], steps=len(lengths)-1,
                       skipped_steps=meta["live_diagnostics"]["skipped_steps"], gps_total=len(fixes),
                       gps_accepted=len(indices), median_reported_gps_accuracy_m=np.median(accuracy),
                       gps_end_to_start_anchor_m=abs(gps[-1] - anchor),
                       anchor_spread_m=float(max(abs(gps[anchor_indices] - anchor))),
                       mark_seconds=manual, gyro_diagnostics=diagnostics, original=base, candidate=fused)
        summaries[short] = reports
        plots[short] = gps - anchor, base_aligned, fused_aligned
    args.output.mkdir(parents=True, exist_ok=True)
    (args.output / "report.json").write_text(json.dumps(summaries, indent=2) + "\n", encoding="utf-8")
    if args.displacement_report:
        args.displacement_report.parent.mkdir(parents=True, exist_ok=True)
        args.displacement_report.write_text(json.dumps(displacement_reports, indent=2, allow_nan=False) + "\n",
                                            encoding="utf-8")
    fig, axes = plt.subplots(1, len(plots), figsize=(11 if len(plots)>1 else 7, 5.6), layout="constrained")
    for ax, (short, traces) in zip(np.atleast_1d(axes), plots.items()):
        for trace, label, color in zip(traces, ("Phone GPS", "Android baseline", "Gyro-first candidate"),
                                       ("#555d70", "#9a460d", "#087c73")):
            ax.plot(trace.real, trace.imag, label=label, color=color)
            ax.scatter(trace[-1].real, trace[-1].imag, color=color, marker="x", s=55)
        ax.set(title=f"{summaries[short]['preset']} · {short}", xlabel="Local east (m)",
               ylabel="Local north (m)", aspect="equal")
        ax.grid(alpha=.2)
    np.atleast_1d(axes)[0].legend(fontsize=8)
    fig.savefig(args.output / "heading.png", dpi=155)
    plt.close(fig)
    for short, report in summaries.items():
        print(short, report["preset"], "GPS", report["gps_accepted"], "/", report["gps_total"], "accepted")
        for arm in ("original", "candidate"):
            print(arm, {key: round(value, 3) for key, value in report[arm].items() if key != "windows"})


if __name__ == "__main__":
    main()
