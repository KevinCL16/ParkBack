"""Replay an optional initial heading alignment on linked field walks."""

import argparse
import json
from pathlib import Path

import numpy as np

from .final_corpus import read_baseline


ANCHOR_M = 5.0
SCORE_AFTER_M = 10.0
MIN_STRAIGHTNESS = 0.93
MIN_OFFSET_DEG = 5.0
MAX_OFFSET_DEG = 35.0
MAX_RESTART_GAP_S = 15.0


def prefix_distance(positions):
    return np.r_[0.0, np.cumsum(np.abs(np.diff(positions)))]


def compare(outbound, return_walk, restart_gap_s):
    """Use only the exit windows to select a signed rotation of the return track."""
    reference = outbound[::-1] - outbound[-1]
    raw = return_walk - return_walk[0]
    reference_m, raw_m = map(prefix_distance, (reference, raw))
    if min(reference_m[-1], raw_m[-1]) < SCORE_AFTER_M:
        raise ValueError("Both walks must cover at least 10 metres")

    ref_anchor = np.interp(ANCHOR_M, reference_m, reference)
    raw_anchor = np.interp(ANCHOR_M, raw_m, raw)
    straightness = min(abs(ref_anchor), abs(raw_anchor)) / ANCHOR_M
    if straightness >= MIN_STRAIGHTNESS:
        angle = float(np.angle(ref_anchor / raw_anchor, deg=True))
    else:
        angle = None

    applied = 0.0
    if not 0 <= restart_gap_s <= MAX_RESTART_GAP_S:
        gate = "restart_gap"
    elif angle is None:
        gate = "unstable_exit_window"
    elif abs(angle) > MAX_OFFSET_DEG:
        gate = "offset_too_large"
    elif abs(angle) < MIN_OFFSET_DEG:
        gate = "offset_too_small"
    else:
        applied, gate = angle, "applied_in_replay"

    adjusted = raw * np.exp(1j * np.deg2rad(applied))
    sample_m = np.arange(SCORE_AFTER_M, min(reference_m[-1], raw_m[-1]) + 1e-9, 1.0)
    expected = np.interp(sample_m, reference_m, reference)
    raw_residuals = abs(np.interp(sample_m, raw_m, raw) - expected)
    adjusted_residuals = abs(np.interp(sample_m, raw_m, adjusted) - expected)
    return dict(restart_gap_s=restart_gap_s, gate=gate, straightness=float(straightness),
                candidate_clockwise_deg=None if angle is None else -angle,
                applied_clockwise_deg=-applied, scored_distance_samples=len(sample_m),
                raw_endpoint_m=float(abs(raw[-1] - reference[-1])),
                aligned_endpoint_m=float(abs(adjusted[-1] - reference[-1])),
                raw_route_agreement_rmse_m=float(np.sqrt(np.mean(raw_residuals ** 2))),
                aligned_route_agreement_rmse_m=float(np.sqrt(np.mean(adjusted_residuals ** 2))))


def run(corpus, baseline):
    sessions = json.loads(corpus.read_text(encoding="utf-8"))["recordings"]
    traces = read_baseline(baseline)
    if set(sessions) != set(traces):
        raise ValueError("Corpus and baseline must contain the same sessions")
    paired, missing = [], []
    for return_id, session in sessions.items():
        outbound_id = session["link"]
        if not outbound_id:
            continue
        if outbound_id not in sessions:
            missing.append(dict(outbound=outbound_id, return_recording=return_id))
            continue
        outbound, return_walk = traces[outbound_id], traces[return_id]
        gap = (return_walk[0][0] - outbound[0][0]) / 1e9 - sessions[outbound_id]["duration_s"]
        replay = compare(np.array([row[1] for row in outbound]),
                         np.array([row[1] for row in return_walk]), gap)
        paired.append(dict(outbound=outbound_id, return_recording=return_id,
                           outbound_gps_fixes=sessions[outbound_id]["gps_fixes"],
                           return_gps_fixes=session["gps_fixes"], **replay))
    return dict(conditions=dict(anchor_m=ANCHOR_M, score_after_m=SCORE_AFTER_M,
                                min_straightness=MIN_STRAIGHTNESS, min_offset_deg=MIN_OFFSET_DEG,
                                max_offset_deg=MAX_OFFSET_DEG, max_restart_gap_s=MAX_RESTART_GAP_S),
                pairs=paired, unavailable_links=missing)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--corpus", type=Path, default=Path("results/final-corpus/report.json"))
    parser.add_argument("--baseline", type=Path, default=Path("results/final-corpus/android.tsv"))
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    report = run(args.corpus, args.baseline)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, indent=2, allow_nan=False) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
