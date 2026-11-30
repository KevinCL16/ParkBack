"""Isolate step length and relative heading on real linked returns and an outdoor holdout."""

import argparse
import json
from pathlib import Path

import numpy as np

from .compare_headings import compare
from .evaluate_local_return import distance_along
from .final_corpus import SCALES, lengths, read_baseline, step_features, trajectory_rmse
from .gps_compare import accepted_gps_fixes
from .pdr import GAME_VECTOR, detect_steps, load_recording, rotation_headings


PAIRS = (("fc15f9fd", "edbf8064"), ("385f1fd4", "0bcad911"), ("77e0f62b", "f0d6213c"))
MODES = ("frozen", "personal", "game", "personal_game")


def find_archive(root, short):
    return next(root.rglob(f"*{short}*.zip"))


def stride_inputs(recording):
    times, _ = detect_steps(recording, "detector")
    features = step_features(recording.events[recording.events.sensor_type == "accelerometer"], times)
    return times, features


def stride_candidates(features, fallback, weights, personal_center):
    reliable = np.isfinite(features).all(axis=1)
    absolute = lengths(features, weights, fallback)
    adjusted = fallback + .5 * ((features - personal_center) / SCALES) @ weights[1:]
    return (np.where(reliable, absolute, np.nan),
            np.where(reliable, np.clip(adjusted, fallback * .85, fallback * 1.15), np.nan))


def heading_change(recording, plot_steps, hardware):
    metadata = recording.metadata
    begin = metadata["start_elapsed_realtime_ns"]
    stats, _ = compare(recording)
    result = np.zeros(len(plot_steps))
    if stats["status"] != "compared" or len(hardware) < 4:
        return result, stats
    intervals = np.diff(hardware) / 1e9
    qualifying = np.flatnonzero(np.convolve((.32 <= intervals) & (intervals <= .95), np.ones(3, dtype=int), "valid") == 3)
    if not len(qualifying):
        return result, stats
    anchor = int(hardware[qualifying[0] + 3])
    series = []
    # Latest sample available at each step; do not extrapolate across a gap.
    for name in ("rotation_vector", GAME_VECTOR):
        times, angle = rotation_headings(recording.events, sensor_type=name, skip_vertical=True)
        requested = np.r_[anchor, plot_steps]
        poses = np.searchsorted(times, requested, "right") - 1
        fresh = (poses >= 0) & (requested - times[poses] <= 250_000_000)
        series.append(np.where(fresh, angle[poses], np.nan))
    diff = np.rad2deg(series[1] - series[0])
    fresh = (plot_steps >= anchor) & np.isfinite(diff[1:]) & np.isfinite(diff[0])
    result[fresh] = (diff[1:][fresh] - diff[0] + 180) % 360 - 180
    stats |= dict(walking_anchor_s=(anchor - begin) / 1e9, walking_comparisons=int(fresh.sum()),
                  walking_p95_deg=float(np.percentile(abs(result[fresh]), 95)) if fresh.any() else None)
    return result, stats


def replay_read(file):
    out, back, live, reference, time_out, time_back = [], [], [], [], [], []
    for row in file.read_text(encoding="utf-8-sig").splitlines():
        kind, *v = row.split("\t")
        if kind == "out":
            time_out.append(int(v[0]))
            out.append(complex(*map(float, v[1:3])))
        if kind == "back":
            time_back.append(int(v[0]))
            back.append(complex(*map(float, v[1:3])))
            live.append(complex(*map(float, v[3:5])))
        if kind == "reference":
            reference.append(complex(*map(float, v[:2])))
        if kind == "meta":
            meta = dict(return_recovered_startup=int(v[0]), return_skipped=int(v[1]),
                        target_up_m=float(v[2]), live_up_m=float(v[3]))
    return tuple(map(np.asarray, (out, back, live, reference, time_out, time_back))) + (meta,)


def setup(archives, folder, model, windows):
    weights = np.asarray(model["weights"])
    o1 = next(rows for session, rows in windows.items() if session.startswith("44e0a48d"))
    center = np.average([row["features"] for row in o1], axis=0, weights=[row["steps"] for row in o1])
    diagnostics = {}
    for out, back in PAIRS:
        signals = {}
        *_, time_out, time_back, meta = replay_read(folder / f"{back}.tsv")
        for side, short, plot_times in (("out", out, time_out), ("back", back, time_back)):
            rec = load_recording(find_archive(archives, short))
            step, features = stride_inputs(rec)
            fallback = rec.metadata["step_length"]["fallback_m"]
            absolute, personal = stride_candidates(features, fallback, weights, center)
            angles, stats = heading_change(rec, plot_times, step)
            estimates = {int(t): (f, p) for t, f, p in zip(step, absolute, personal)}
            signals[side] = [(t, *estimates.get(t, (float("nan"), float("nan"))), angle)
                             for t, angle in zip(plot_times[1:], angles[1:])]
            diagnostics[short] = stats | {"hardware_steps": len(step), "recorded_fallback_m": fallback}
        for mode in MODES:
            with (folder / f"{back}-{mode}-input.tsv").open("w", encoding="utf-8") as file:
                for side, rows in signals.items():
                    for t, absolute, personal, angle in rows:
                        length = absolute if mode == "frozen" else personal if "personal" in mode else np.nan
                        delta = angle if "game" in mode else 0.
                        if np.isfinite(length) or delta != 0.:
                            value = str(length) if np.isfinite(length) else "NaN"
                            file.write(f"{side}\t{t}\t{value}\t{delta}\n")
    return diagnostics


def score(folder):
    report = {}
    for out_id, back_id in PAIRS:
        out, raw, _, reference, time_out, time_back, meta = replay_read(folder / f"{back_id}.tsv")
        ref_dist, back_dist = distance_along(out[::-1]), distance_along(raw)
        common = np.arange(10., min(ref_dist[-1], back_dist[-1]), 1.)
        stats = {}
        released = tuple(mode for mode in ("production", "production_ml") if (folder / f"{back_id}-{mode}.tsv").exists())
        for mode in ("shipped", *MODES, *released):
            suffix = "" if mode == "shipped" else f"-{mode}"
            a, b, c, r, ot, bt, _ = replay_read(folder / f"{back_id}{suffix}.tsv")
            if not np.array_equal(ot, time_out) or not np.array_equal(bt, time_back):
                raise ValueError("Candidate modified the step times")
            errors = abs(np.interp(common, back_dist, c) - np.interp(common, ref_dist, a[::-1] - a[-1]))
            stats[mode] = dict(out_m=float(distance_along(a)[-1]), return_m=float(distance_along(b)[-1]),
                               raw_end_gap_m=float(abs(b[-1] - r[-1])), display_end_gap_m=float(abs(c[-1] - r[-1])),
                               display_rmse_m=float(np.sqrt(np.mean(errors**2))))
        report[back_id] = {"outbound": out_id, "matched_metres": len(common), **meta, **stats}
    return report


def gps_holdout(archives, model, windows):
    o1 = next(rows for session, rows in windows.items() if session.startswith("44e0a48d"))
    center = np.average([row["features"] for row in o1], axis=0, weights=[row["steps"] for row in o1])
    recording = load_recording(find_archive(archives, "ce155291"))
    m = recording.metadata
    step, features = stride_inputs(recording)
    fallback = m["step_length"]["fallback_m"]
    absolute, personal = stride_candidates(features, fallback, np.asarray(model["weights"]), center)
    baseline = read_baseline(Path("results/final-corpus/android.tsv"))[m["session_id"]]
    t = np.asarray([r[0] for r in baseline], dtype=np.int64)
    start = m["start_elapsed_realtime_ns"]
    p = np.asarray([r[1] for r in baseline])
    _, _, gps_time, gps, _ = accepted_gps_fixes(recording)
    marks = recording.events[recording.events.sensor_type == "annotation"]
    first = (int(marks[marks.annotation == "walking"].timestamp_ns.iloc[0]) - start) / 1e9
    end = (int(marks[marks.annotation == "stationary"].timestamp_ns.iloc[-1]) - start) / 1e9
    sections = windows[m["session_id"]]
    stats = {}
    for mode, estimate in (("shipped", None), ("frozen", absolute), ("personal", personal)):
        use = (np.where(np.isfinite(estimate), estimate, fallback) if estimate is not None
               else np.full(len(step), fallback))
        by_time = dict(zip(step, use))
        d = np.diff(p)
        for i, (ns, _, l) in enumerate(baseline[1:]):
            if l > 0:
                d[i] *= by_time.get(ns, l) / l
        points = np.r_[p[0], p[0]+np.cumsum(d)]
        sec = (step - start) / 1e9
        errors = [abs(use[(row["start_s"] < sec) & (sec <= row["end_s"])].sum() - row["distance_m"])
                  for row in sections]
        stats[mode] = trajectory_rmse((t-start)/1e9, points, gps_time, gps, first, end) | {
            "windows": len(errors), "window_distance_mae_m": float(np.mean(errors))}
    return stats


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("setup", "score"))
    parser.add_argument("archives", type=Path)
    parser.add_argument("traces", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    source = Path("results/final-corpus")
    model = json.loads((source / "model.json").read_text())
    windows = json.loads((source / "reference_windows.json").read_text())
    if args.action == "setup":
        result = setup(args.archives, args.traces, model, windows)
    else:
        result = dict(garage=score(args.traces), gps_holdout=gps_holdout(args.archives, model, windows))
    args.output.write_text(json.dumps(result, allow_nan=False, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
