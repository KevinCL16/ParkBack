"""Audit field recordings and evaluate supervised, GPS-labelled step length."""

import argparse
from collections import defaultdict
import hashlib
import json
from pathlib import Path

import numpy as np
from matplotlib import pyplot as plt

from .gps_compare import accepted_gps_fixes
from .height import relative_height
from .pdr import detect_steps, load_recording

HOLDOUT = "ce155291"
DEFAULTS = np.array([1.9, 5.0**0.25])
SCALES = np.array([0.30, 0.25])
RIDGE = 0.05
BOUNDS = (0.35, 1.10)


def step_features(acceleration, step_times):
    """Causal cadence and acceleration spread; unavailable rows remain NaN."""
    times = acceleration.timestamp_ns.to_numpy(dtype=np.int64)
    magnitudes = np.linalg.norm(acceleration[["value_0", "value_1", "value_2"]].to_numpy(), axis=1)
    features = np.full((len(step_times), 2), np.nan)
    for i, t in enumerate(step_times[1:], 1):
        interval = (t - step_times[i - 1]) / 1e9
        if not .32 <= interval <= .95:
            continue
        left = np.searchsorted(times, t - 800_000_000)
        right = np.searchsorted(times, t, "right")
        ts = times[left:right]
        if (len(ts) < 8 or ts[-1] - ts[0] < 250_000_000 or t - ts[-1] > 100_000_000
                or np.diff(ts).max() > 100_000_000):
            continue
        values = np.sort(magnitudes[left:right])
        spread = values[int(.95 * (len(values) - 1))] - values[int(.05 * (len(values) - 1))]
        if spread >= .1:
            features[i] = (1 / interval, spread**0.25)
    return features


def gps_windows(times, positions, step_s, features):
    """Non-overlapping near-straight GPS chords with aligned hardware steps."""
    first, last, windows = 0, 1, []
    while last < len(times):
        start, end = times[first], times[last]
        if end - times[last - 1] > 3:
            first, last = last, last + 1
            continue
        if end - start < 20:
            last += 1
            continue
        selected = (start < step_s) & (step_s <= end)
        steps, values = step_s[selected], features[selected]
        course = positions[last] - positions[first]
        distance = abs(course)
        corners = np.interp(np.linspace(start, end, 4), times[first:last+1], positions[first:last+1])
        chords = np.diff(corners)
        if (len(steps) >= 14 and 16 <= distance <= 3.1 * (end - start)
                and np.max(np.diff(np.r_[start, steps, end])) <= 2.5
                and np.all(abs(chords) >= 3) and np.all(np.abs(np.angle(chords / course)) <= np.deg2rad(35))
                and .35 <= distance / len(steps) <= 1.4
                and np.isfinite(values).all(axis=1).sum() >= .85 * len(steps)):
            mean = np.where(np.isfinite(values), values, DEFAULTS).mean(axis=0)
            windows.append(dict(start_s=float(start), end_s=float(end), distance_m=float(distance),
                                steps=len(steps), features=mean.tolist()))
            first, last = last, last + 1
        else:
            first = min(last, int(np.searchsorted(times, start + 5)))
    return windows


def fit(windows):
    if len(windows) < 3:
        raise ValueError("Too few walking windows for the step model.")
    x = (np.array([row["features"] for row in windows]) - DEFAULTS) / SCALES
    x = np.c_[np.ones(len(x)), x]
    y = np.array([row["distance_m"] / row["steps"] for row in windows])
    weights = np.linalg.solve(x.T @ x / len(y) + np.diag([0., RIDGE, RIDGE]), x.T @ y / len(y))
    return weights, float(np.mean(y))


def lengths(features, weights, fallback):
    reliable = np.isfinite(features).all(axis=1)
    x = (features[reliable] - DEFAULTS) / SCALES
    result = np.full(len(features), fallback)
    result[reliable] = np.clip(weights[0] + x @ weights[1:], *BOUNDS)
    return result


def evaluate_windows(windows, weights, fixed):
    y = np.array([row["distance_m"] for row in windows])
    counts = np.array([row["steps"] for row in windows])
    pred = lengths(np.array([row["features"] for row in windows]), weights, fixed) * counts
    return dict(windows=len(y), fixed_mae_m=float(np.mean(abs(counts * fixed - y))),
                learned_mae_m=float(np.mean(abs(pred - y))), fixed_o1_mae_m=float(np.mean(abs(counts * .741 - y))))


def read_baseline(path):
    traces = defaultdict(list)
    for line in path.read_text(encoding="utf-8-sig").splitlines():
        session, t, east, north, length = line.split("\t")
        traces[session].append((int(t), complex(float(east), float(north)), float(length)))
    return traces


def learned_trace(baseline, hardware, features, weights, fixed):
    by_time = dict(zip(hardware, lengths(features, weights, fixed)))
    deltas = np.diff(np.array([row[1] for row in baseline]))
    # Keep Android's startup treatment and heading. Substitute only hardware step lengths.
    for i, (time, _, old_length) in enumerate(baseline[1:]):
        if old_length > 0:
            deltas[i] *= by_time.get(time, old_length) / old_length
    return np.r_[0j, np.cumsum(deltas)]


def trajectory_rmse(pts_t, pts, gps_t, gps, first, last):
    initial = np.flatnonzero(gps_t < first)[-3:]
    score = (first <= gps_t) & (gps_t <= last)
    if len(initial) != 3 or not score.any():
        return None
    anchor = np.median(gps[initial].real) + 1j * np.median(gps[initial].imag)
    pred = np.interp(gps_t[score], pts_t, pts) - np.interp(first, pts_t, pts)
    residual = abs(pred - (gps[score] - anchor))
    return dict(n=int(score.sum()), rmse_m=float(np.sqrt(np.mean(residual**2))),
                terminal_m=float(residual[-1]), imu_start_end_m=float(abs(pts[-1])))


def plot_o2(path, time, original, learned, gps_t, gps, first):
    initial = gps[gps_t < first][-3:]
    if len(initial) != 3:
        return
    anchor = np.median(initial.real) + 1j * np.median(initial.imag)
    fig, ax = plt.subplots(figsize=(6.1, 5.2), layout="constrained")
    ax.plot(gps.real - anchor.real, gps.imag - anchor.imag, color="#64748b", label="Phone GPS")
    for trace, label, color in ((original, "Fixed step length", "#b45309"),
                                (learned, "Learned step length", "#00796b")):
        local = trace - np.interp(first, time, trace)
        ax.plot(local.real, local.imag, color=color, label=label)
        ax.scatter(local[-1].real, local[-1].imag, marker="x", c=color, s=65)
    ax.set(title="O2 held-out outdoor route", xlabel="Local east (m)", ylabel="Local north (m)", aspect="equal")
    ax.grid(alpha=.2)
    ax.legend(fontsize=9)
    fig.savefig(path, dpi=170)
    plt.close(fig)


def audit(recording, source, baseline):
    m = recording.metadata
    origin = m["start_elapsed_realtime_ns"]
    steps, _ = detect_steps(recording, "detector")
    x = step_features(recording.events[recording.events.sensor_type == "accelerometer"], steps)
    _, height = relative_height(recording)
    marks = recording.events[recording.events.sensor_type == "annotation"]
    manual = {label: [(int(t) - origin) / 1e9 for t in marks.loc[marks.annotation == label, "timestamp_ns"]]
              for label in ("walking", "stationary", "waypoint", "turn_left", "turn_right")}
    stats = dict(id=m["session_id"], version=m["app_version"], preset=m.get("field_test"),
                 raw_sha256=hashlib.sha256(source.read_bytes()).hexdigest(),
                 duration_s=m["duration_ns"] / 1e9, raw_events=len(recording.events),
                 sensor_counts={str(k): int(v) for k, v in recording.events.sensor_type.value_counts().items()},
                 link=m.get("return_reference_session_id"), hardware_steps=len(steps),
                 reconstructed_steps=len(baseline) - 1, fixed_setting_m=m.get("step_length", {}).get("fallback_m")
                 or m.get("live_preview", {}).get("step_length_m") or .7,
                 reconstructed_distance_m=float(sum(row[2] for row in baseline)),
                 imu_start_end_m=float(abs(baseline[-1][1])), pressure_end_minus_start_m=height.get("final_relative_height_m"),
                 marks=manual, gps_fixes=0 if recording.gps is None else len(recording.gps))
    if recording.gps is None:
        return stats, steps, x, [], None
    _, accepted, gps_t, gps, _ = accepted_gps_fixes(recording)
    stats["gps_accepted"] = len(accepted)
    windows = gps_windows(gps_t, gps, (steps - origin) / 1e9, x)
    return stats, steps, x, windows, (gps_t, gps)


def run(recordings, baseline, output):
    traces = read_baseline(baseline)
    sessions, groups, labels, data = {}, defaultdict(list), {}, {}
    for source in recordings:
        recording = load_recording(source)
        session = recording.metadata["session_id"]
        if recording.metadata["synthetic"] or session in sessions:
            raise ValueError(f"Expected unique real recordings: {source}")
        stats, steps, features, windows, gps = audit(recording, source, traces[session])
        labels[session] = windows
        sessions[session] = stats
        data[session] = (recording, steps, features, gps)
        if windows:
            groups[stats["link"] or session].extend(windows)
    if set(traces) != set(sessions):
        raise ValueError("The Android replay and input corpus must contain the same sessions.")
    for session, stats in sessions.items():
        linked = stats["link"]
        if linked in sessions:
            stats["linked_pdr_endpoint_m"] = float(abs(traces[linked][-1][1] + traces[session][-1][1]))
        elif linked:
            stats["linked_zip_missing"] = True
    test_keys = [key for key in groups if key.startswith(HOLDOUT)]
    if len(test_keys) != 1:
        raise ValueError("O2 was absent or had insufficient walking windows.")
    holdout = test_keys[0]
    development = {key: windows for key, windows in groups.items() if key != holdout}
    scoring = {}
    for key, evaluation in development.items():
        other = [row for group, rows in development.items() if group != key for row in rows]
        weights, fixed = fit(other)
        scoring[key] = evaluate_windows(evaluation, weights, fixed)
    fit_data = [row for rows in development.values() for row in rows]
    weights, fixed = fit(fit_data)
    final = evaluate_windows(groups[holdout], weights, fixed)
    output.mkdir(parents=True, exist_ok=True)
    for session, (recording, steps, features, gps) in data.items():
        base = traces[session]
        predicted = learned_trace(base, steps, features, weights, sessions[session]["fixed_setting_m"])
        sessions[session]["learned_imu_start_end_m"] = float(abs(predicted[-1]))
        sessions[session]["learned_reliable_steps"] = int(np.isfinite(features).all(axis=1).sum())
        if session == holdout:
            origin = recording.metadata["start_elapsed_realtime_ns"]
            pts_t = (np.array([r[0] for r in base], dtype=np.int64) - origin) / 1e9
            marks = sessions[session]["marks"]
            first, last = marks["walking"][0], marks["stationary"][-1]
            original = np.array([r[1] for r in base])
            final["trajectory_android"] = trajectory_rmse(pts_t, original, *gps, first, last)
            final["trajectory_learned"] = trajectory_rmse(pts_t, predicted, *gps, first, last)
            plot_o2(output / "o2_overlay.png", pts_t, original, predicted, *gps, first)
    model = dict(algorithm="supervised_ridge_v1", features=["cadence_hz", "amplitude_quarter_power"],
                 defaults=DEFAULTS.tolist(), scales=SCALES.tolist(), weights=weights.tolist(), bounds_m=BOUNDS,
                 ridge=RIDGE, training_groups=list(development), training_windows=len(fit_data),
                 independent_group=holdout)
    report = dict(recordings=sessions, development_leave_group_out=scoring, o2_holdout=final,
                  windows_by_session={key: len(rows) for key, rows in labels.items()}, model=model)
    for name, obj in (("report", report), ("model", model), ("reference_windows", labels)):
        (output / f"{name}.json").write_text(json.dumps(obj, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(dict(sessions=len(sessions), windows_by_session=report["windows_by_session"],
                          model=model, cross_validation=scoring, holdout=final), indent=2))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("recordings", type=Path, nargs="+")
    parser.add_argument("--android-baseline", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    run(args.recordings, args.android_baseline, args.output)


if __name__ == "__main__":
    main()
