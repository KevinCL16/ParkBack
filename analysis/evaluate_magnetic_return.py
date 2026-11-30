"""Replay automatic backtracking using the recorded phone magnetometer and walked route."""

import argparse
from collections import Counter
import csv
import json
from pathlib import Path
import zipfile

import numpy as np

from .evaluate_local_return import distance_along


PAIRS = (("385f1fd4", "0bcad911"), ("77e0f62b", "f0d6213c"), ("fab6dbb0", "8d9d551c"))
WINDOW_M = 24
LOOKBACK = np.arange(WINDOW_M, -1, -1)
SCALES = np.linspace(.85, 1.15, 5)


def read_phone_features(path, step_ns):
    magnetic, rotation = [], []
    with zipfile.ZipFile(path) as archive, archive.open("sensors.csv") as content:
        for row in csv.DictReader(line.decode("utf-8-sig") for line in content):
            kind, count = row["sensor_type"], int(row["value_count"])
            if kind == "magnetometer" and count >= 3 and int(row["accuracy"]) > 0:
                magnetic.append([int(row["timestamp_ns"]), *(float(row[f"value_{i}"]) for i in range(3))])
            elif kind == "rotation_vector" and count >= 3:
                q = [float(row[f"value_{i}"]) for i in range(min(count, 4))]
                if len(q) == 3:
                    q.append(np.sqrt(max(0., 1. - np.dot(q, q))))
                rotation.append([int(row["timestamp_ns"]), *q])
    features = np.full((len(step_ns), 2), np.nan)
    if not magnetic or not rotation:
        return features
    magnetic = np.array(sorted(magnetic, key=lambda row: row[0]))
    rotation = np.array(sorted(rotation, key=lambda row: row[0]))
    index = np.searchsorted(rotation[:, 0], magnetic[:, 0], side="right") - 1
    available = (index >= 0) & (magnetic[:, 0] - rotation[index, 0] <= 150_000_000)
    magnetic, index = magnetic[available], index[available]
    q = rotation[index, 1:]
    norms = np.linalg.norm(q, axis=1)
    valid = (norms > 0) & np.isfinite(norms) & np.isfinite(magnetic[:, 1:]).all(axis=1)
    time, vectors = magnetic[valid, 0], magnetic[valid, 1:]
    x, y, z, w = (q[valid] / norms[valid, None]).T
    up = np.column_stack((2 * (x*z - y*w), 2 * (y*z + x*w), 1 - 2 * (x*x + y*y)))
    vertical = np.sum(vectors * up, axis=1)
    horizontal = np.sqrt(np.maximum(0., np.sum(vectors**2, axis=1) - vertical**2))
    samples = np.column_stack((vertical, horizontal))
    for i, end in enumerate(step_ns):
        left, right = time.searchsorted((end - 350_000_000, end), side="right")
        if right - left >= 3:
            features[i] = np.median(samples[left:right], axis=0)
    return features


def interpolate(distance, features, position):
    return np.stack([np.interp(position, distance, channel) for channel in features.T], axis=-1)


def find_match(reference_arc, reference_features, progress, observed_window):
    search_radius = min(25., 4. + .20 * progress)
    first = np.ceil(progress - search_radius)
    last = min(progress + search_radius, reference_arc[-1] - 2.)
    positions = np.arange(first, last + 1e-9)
    if not len(positions):
        return None, "outside_search"
    if not np.isfinite(observed_window).all():
        return None, "missing_field"
    observed_delta = observed_window - observed_window.mean(axis=0)
    observed_norm = np.linalg.norm(observed_delta)
    if observed_norm < 2. * np.sqrt(len(observed_window)):
        return None, "weak_field_variation"
    query = positions[:, None, None] - SCALES[None, :, None] * LOOKBACK[None, None, :]
    known = interpolate(reference_arc, reference_features, query)
    known_delta = known - known.mean(axis=2, keepdims=True)
    known_norm = np.linalg.norm(known_delta, axis=(2, 3))
    eligible = ((query[:, :, 0] >= 0.) & np.isfinite(known_norm)
                & (known_norm >= 2. * np.sqrt(len(observed_window))))
    correlation = np.divide(np.sum(known_delta * observed_delta, axis=(2, 3)), known_norm * observed_norm,
                            out=np.full(known_norm.shape, -1.), where=eligible)
    best, scale_index = np.unravel_index(np.argmax(correlation), correlation.shape)
    score = correlation[best, scale_index]
    if score < .88:
        return None, "low_correlation"
    alternative = correlation[abs(positions - positions[best]) > 3.]
    margin = score - alternative.max(initial=-1.)
    rms = np.sqrt(np.mean((known[best, scale_index] - observed_window)**2))
    if margin < .15:
        return None, "ambiguous_progress"
    if rms > 5.:
        return None, "large_field_difference"
    return (float(positions[best]), float(score), float(margin), float(rms)), "unique"


def correct(reference, reference_features, observed, observed_features):
    reference_arc, observed_arc = distance_along(reference), distance_along(observed)
    corrected = observed.copy()
    gates, matches, accepted = Counter(), [], []
    previous = None
    streak = 0
    next_query = WINDOW_M
    offset = target = 0j
    for i in range(1, len(observed)):
        progress = observed_arc[i]
        if progress >= next_query:
            next_query = progress + 2.
            window = interpolate(observed_arc[:i+1], observed_features[:i+1], progress - LOOKBACK)
            match, gate = find_match(reference_arc, reference_features, progress, window)
            gates[gate] += 1
            if match is None:
                previous, streak = None, 0
                # Finish no outstanding correction once the match loses support.
                target = offset
            else:
                position, score, margin, rms = match
                consistent = previous is not None and (
                    .55 <= (position - previous[1]) / (progress - previous[0]) <= 1.45
                )
                streak = streak + 1 if consistent else 1
                previous = progress, position
                match_row = dict(walked_m=float(progress), matched_m=position, correlation=score,
                                 separation=margin, field_rms_ut=rms, streak=streak)
                matches.append(match_row)
                displacement = np.interp(position, reference_arc, reference) - observed[i]
                if streak >= 3 and abs(displacement) <= 7.:
                    target = displacement
                    accepted.append(match_row | {"translation_m": float(abs(displacement))})
                else:
                    target = offset
        change = target - offset
        if abs(change) > 0.:
            offset += change * min(1., .35 / abs(change))
        corrected[i] += offset
    return corrected, dict(queries=sum(gates.values()), gates=dict(gates),
                           unique_windows=len(matches), committed_windows=len(accepted),
                           candidates=matches, accepted=accepted,
                           adjusted_steps=int(np.count_nonzero(abs(corrected - observed) > 1e-7)))


def load_path(path, tag, start_column):
    rows = [line.split("\t") for line in path.read_text(encoding="utf-8-sig").splitlines()]
    records = [row for row in rows if row[0] == tag]
    times = np.array([int(row[1]) for row in records], dtype=np.int64)
    points = np.array([complex(*map(float, row[start_column:start_column+2])) for row in records])
    if len(points) < 2 or np.any(np.diff(times) <= 0):
        raise ValueError(f"Invalid or missing {tag} in {path}")
    return times, points


def evaluate(archive_root, traces):
    references, returns = {}, {}
    for out, back in PAIRS:
        trace = traces / f"{back}.tsv"
        out_archive, back_archive = (next(archive_root.rglob(f"*{code}*.zip")) for code in (out, back))
        time, planar = load_path(trace, "outbound_point", 2)
        references[out] = (planar[::-1] - planar[-1], read_phone_features(out_archive, time)[::-1])
        time, displayed = load_path(trace, "live_point", 4)
        returns[back] = displayed, read_phone_features(back_archive, time)
    report = {"linked": {}, "swapped": {}}
    for out, back in PAIRS:
        shown, seen = returns[back]
        for reference_id, (reference, saved) in references.items():
            fixed, result = correct(reference, saved, shown, seen)
            if reference_id == out:
                report["linked"][back] = result | dict(
                    outbound=out, baseline_endpoint_gap_m=float(abs(shown[-1] - reference[-1])),
                    candidate_endpoint_gap_m=float(abs(fixed[-1] - reference[-1])),
                    outbound_feature_steps=int(np.isfinite(saved).all(axis=1).sum()),
                    return_feature_steps=int(np.isfinite(seen).all(axis=1).sum()),
                )
            else:
                report["swapped"][f"{reference_id}/{back}"] = result
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archives", type=Path)
    parser.add_argument("traces", type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    report = evaluate(args.archives, args.traces)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    for kind, pairs in report.items():
        for pair, result in pairs.items():
            print(kind, pair, f"{result['unique_windows']}/{result['queries']} unique, "
                              f"{result['committed_windows']} accepted, {result['adjusted_steps']} adjusted", 
                  result.get("baseline_endpoint_gap_m", ""), result.get("candidate_endpoint_gap_m", ""))


if __name__ == "__main__":
    main()
