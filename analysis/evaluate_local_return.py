"""Use completed straight legs to estimate, and prospectively apply, return yaw bias."""

import argparse
import json
from pathlib import Path

import numpy as np

from .final_corpus import read_baseline


LEG_M = 5.0
MIN_STRAIGHTNESS = .93
MAX_CORRECTION_DEG = 12


def distance_along(points):
    return np.r_[0., np.cumsum(abs(np.diff(points)))]


def correct(reference, raw):
    expected_m, observed_m = distance_along(reference), distance_along(raw)
    if min(expected_m[-1], observed_m[-1]) < LEG_M:
        return raw, np.zeros(1)
    arc = np.arange(0., min(expected_m[-1], observed_m[-1]), LEG_M)
    expected = np.diff(np.interp(arc, expected_m, reference))
    observed = np.diff(np.interp(arc, observed_m, raw))
    valid = np.minimum(abs(expected), abs(observed)) >= MIN_STRAIGHTNESS * LEG_M
    degrees = np.full(len(expected), np.nan)
    degrees[valid] = np.angle(expected[valid]/observed[valid], deg=True)
    degrees[abs(degrees) > 25] = np.nan
    corrections = np.zeros(len(arc))
    for index in range(3, len(arc)):
        recent = degrees[max(0, index - 5):index]
        recent = recent[np.isfinite(recent)]
        target = 0.
        if len(recent) >= 3 and np.median(abs(recent-np.median(recent))) <= 4:
            target = np.clip(np.median(recent), -MAX_CORRECTION_DEG, MAX_CORRECTION_DEG)
        corrections[index] = corrections[index-1] + np.clip(target-corrections[index-1], -4, 4)
    offset = corrections[np.searchsorted(arc, observed_m[:-1], side="right")-1]
    candidate = np.r_[raw[0], raw[0]+np.cumsum(np.diff(raw)*np.exp(1j*np.deg2rad(offset)))]
    return candidate, corrections


def audit(baseline, corpus):
    tracks = read_baseline(baseline)
    sessions = json.loads(corpus.read_text(encoding="utf-8"))["recordings"]
    scores = {}
    for session, item in sessions.items():
        reference_id = item["link"]
        if reference_id not in tracks:
            continue
        out, back = tracks[reference_id], tracks[session]
        gap = (back[0][0]-out[0][0])/1e9-sessions[reference_id]["duration_s"]
        reference = np.array([row[1] for row in out])[::-1]
        reference -= reference[0]
        original = np.array([row[1] for row in back])
        candidate, corrections = correct(reference, original)
        meters = np.arange(10, min(distance_along(original)[-1], distance_along(reference)[-1]), 1.)
        expected = np.interp(meters, distance_along(reference), reference)
        def score(track):
            residual = np.interp(meters, distance_along(track), track)-expected
            return dict(route_agreement_rmse_m=float(np.sqrt(np.mean(abs(residual)**2))),
                        endpoint_gap_m=float(abs(track[-1]-reference[-1])))
        scores[session] = dict(outbound=reference_id, gap_s=gap,
                               route_samples=len(meters), original=score(original), candidate=score(candidate),
                               correction_degrees=corrections.tolist())
    return scores


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline", type=Path, default=Path("results/final-corpus/android.tsv"))
    parser.add_argument("--corpus", type=Path, default=Path("results/final-corpus/report.json"))
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    result = audit(args.baseline, args.corpus)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, indent=2, allow_nan=False)+"\n", encoding="utf-8")
    for session, trial in result.items():
        print(session[:8], trial["original"], trial["candidate"])


if __name__ == "__main__":
    main()
