"""Score local-coordinate replay of the Android heading-and-height matcher."""

import argparse
import json
from pathlib import Path

import numpy as np

from .evaluate_local_return import distance_along
from .evaluate_route_scale import read_trace


RETURNS = ("0bcad911", "f0d6213c", "8d9d551c")


def read_candidate(path):
    rows = [line.split("\t") for line in path.read_text(encoding="utf-8-sig").splitlines()]
    candidate = [r for r in rows if r[0] == "candidate"]
    matches, commits = next(tuple(map(int, r[1:])) for r in rows if r[0] == "matches")
    return (np.asarray([int(r[1]) for r in candidate], dtype=np.int64),
            np.asarray([complex(float(r[2]), float(r[3])) for r in candidate]), matches, commits)


def evaluate(folder):
    report = {"linked": {}, "swapped": {}}
    for walked in RETURNS:
        trace = folder / f"{walked}.tsv"
        _, raw, baseline = read_trace(trace)
        times = np.asarray([int(line.split("\t")[1]) for line in trace.read_text(encoding="utf-8-sig").splitlines()
                            if line.startswith("live_point\t")], dtype=np.int64)
        raw_arc = distance_along(raw)
        for saved in RETURNS:
            change_times, candidate, matches, commits = read_candidate(folder / f"{saved}-{walked}.tsv")
            if not np.array_equal(change_times, times) or not np.isfinite(candidate).all():
                raise ValueError(f"Candidate timestamps or positions differ for {saved}-{walked}")
            moved = abs(baseline - candidate) > 1e-7
            info = dict(matched_windows=matches, committed_windows=commits, adjusted_steps=int(moved.sum()),
                        first_adjusted_m=float(raw_arc[moved][0]) if moved.any() else None,
                        maximum_shift_m=float(abs(baseline - candidate).max()))
            if saved != walked:
                report["swapped"][f"{saved}/{walked}"] = info
                continue
            reference, _, _ = read_trace(folder / f"{saved}.tsv")
            ref_arc = distance_along(reference)
            # Freeze the distance grid and correspondence for both versions. Do not
            # rescore using the matcher's chosen location or the adjusted path length.
            distances = np.arange(10., min(ref_arc[-1], raw_arc[-1]), 1.)
            expected = np.interp(distances, ref_arc, reference)
            for label, path in (("baseline", baseline), ("candidate", candidate)):
                samples = np.interp(distances, raw_arc, path)
                error = abs(samples - expected)
                info[label] = dict(route_agreement_rmse_m=float(np.sqrt(np.mean(error**2))),
                                   endpoint_gap_m=float(abs(path[-1] - reference[-1])),
                                   highest_route_gap_m=float(error.max()))
            old_errors = abs(np.interp(distances, raw_arc, baseline) - expected)
            new_errors = abs(np.interp(distances, raw_arc, candidate) - expected)
            info.update(walk_steps=len(times) - 1, scored_metres=len(distances),
                        samples_improved=int((old_errors - new_errors > .05).sum()),
                        samples_worsened=int((new_errors - old_errors > .05).sum()))
            report["linked"][walked] = info
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("traces", type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    result = evaluate(args.traces)
    args.output.write_text(json.dumps(result, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    for kind, items in result.items():
        for pair, item in items.items():
            print(kind, pair, item["matched_windows"], item["committed_windows"], item.get("baseline"), item.get("candidate"))


if __name__ == "__main__":
    main()
