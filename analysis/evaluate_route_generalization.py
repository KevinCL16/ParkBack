"""Score heading selection and both step-length policies on common, chronological garage replays."""

import argparse
import json
from pathlib import Path

import numpy as np

from .evaluate_local_return import distance_along


PAIRS = {"61bbe2ef": "3557cbc0", "edbf8064": "fc15f9fd", "0bcad911": "385f1fd4", "f0d6213c": "77e0f62b"}
STEP_MODES = ("fixed", "learned")
HEADING_MODES = ("compass", "relative", "adaptive")


def read_replay(path):
    references = {"compass": [], "relative": []}
    positions = {"raw": [], "compass": [], "relative": [], "adaptive": []}
    mode, times = [], []
    for line in path.read_text(encoding="utf-8-sig").splitlines():
        row = line.split("\t")
        if row[0] == "reference":
            references[row[1]].append(complex(float(row[2]), float(row[3])))
        elif row[0] == "point":
            times.append(int(row[1]))
            mode.append(row[-1] == "true")
            for i, key in enumerate(positions):
                positions[key].append(complex(float(row[2+2*i]), float(row[3+2*i])))
        elif row[0] == "decision":
            chosen = {"has_both_heading_streams": row[1] == "true", "used_relative": row[2] == "true",
                      "decision_m": int(row[3]) if row[3] != "null" else None}
    return references, positions, np.asarray(mode), np.asarray(times, dtype=np.int64), chosen


def score_pair(replays):
    common_end = min(distance_along(p)[-1] for references, positions, _, _, _ in replays.values()
                     for p in [*references.values(), positions["raw"]])
    metres = np.arange(10., common_end, 1.)
    result = {"common_samples": len(metres)}
    if not np.array_equal(replays["fixed"][3], replays["learned"][3]):
        raise ValueError("Step times changed when the stride model was enabled")
    for step, (references, positions, mode, _, decision) in replays.items():
        arc = distance_along(positions["raw"])
        expected = {k: np.interp(metres, distance_along(v), v) for k, v in references.items()}
        active = mode[np.searchsorted(arc, metres, side="right") - 1]
        by_heading = {}
        for heading in HEADING_MODES:
            end_mode = "relative" if heading == "adaptive" and decision["used_relative"] else heading
            if end_mode == "adaptive":
                end_mode = "compass"
            profile = expected[heading] if heading != "adaptive" else np.where(active, expected["relative"], expected["compass"])
            positions_at_m = np.interp(metres, arc, positions[heading])
            by_heading[heading] = dict(rms_m=float(np.sqrt(np.mean(abs(positions_at_m-profile)**2))),
                                      endpoint_m=float(abs(positions[heading][-1]-references[end_mode][-1])))
        result[step] = by_heading | decision
    return result


def evaluate(folder):
    linked, swapped = {}, {}
    for saved in PAIRS:
        for walked in PAIRS:
            replays = {step: read_replay(folder / f"{saved}-{walked}-{step}.tsv") for step in STEP_MODES}
            if saved == walked:
                linked[walked] = score_pair(replays)
            else:
                swapped[f"{saved}/{walked}"] = {step: trace[-1] for step, trace in replays.items()}
    summary = {}
    for step in STEP_MODES:
        for heading in HEADING_MODES:
            values = [pair[step][heading] for pair in linked.values()]
            summary[f"{step}_{heading}"] = dict(
                endpoint_mean_m=float(np.mean([row["endpoint_m"] for row in values])),
                endpoint_max_m=max(row["endpoint_m"] for row in values),
                within_5m=sum(row["endpoint_m"] <= 5. for row in values),
                route_count=len(values),
                rms_mean_m=float(np.mean([row["rms_m"] for row in values])),
                rms_max_m=max(row["rms_m"] for row in values))
    return dict(linked=linked, summary=summary, swapped=swapped)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("traces", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    result = evaluate(args.traces)
    args.output.write_text(json.dumps(result, allow_nan=False, indent=2) + "\n", encoding="utf-8")
    for name, row in result["summary"].items():
        print(name, row)


if __name__ == "__main__":
    main()
