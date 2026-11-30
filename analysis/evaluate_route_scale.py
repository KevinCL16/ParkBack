"""Test whether bends shared with the stored route can calibrate future return distance."""

import argparse
from dataclasses import dataclass
import json
from pathlib import Path

import numpy as np

from .evaluate_local_return import distance_along


GRID_M = .5
CHORD_M = 2.
PEAK_RADIUS_M = 3.
CONFIRM_M = CHORD_M + PEAK_RADIUS_M
MIN_BEND_DEG = 35.
MIN_LEG_M = 8.


@dataclass(frozen=True)
class Bend:
    metres: float
    degrees: float


def bends(track):
    arc = distance_along(track)
    grid = np.arange(0., arc[-1] + 1e-9, GRID_M)
    points = np.interp(grid, arc, track)
    chord = round(CHORD_M / GRID_M)
    radius = round(PEAK_RADIUS_M / GRID_M)
    center = points[chord:-chord]
    if len(points) < 1 + 2 * (chord + radius):
        return []
    incoming = center - points[:-2 * chord]
    outgoing = points[2 * chord:] - center
    strong = np.minimum(abs(incoming), abs(outgoing)) >= 1.25
    angle = np.zeros(len(center))
    angle[strong] = np.angle(outgoing[strong] / incoming[strong], deg=True)
    strength = abs(angle)
    result = []
    for i in range(radius, len(center) - radius):
        distance = float(grid[i + chord])
        window = strength[i - radius:i + radius + 1]
        if (MIN_BEND_DEG <= strength[i] <= 135. and np.argmax(window) == radius
                and (not result or distance - result[-1].metres >= 2 * PEAK_RADIUS_M)):
            result.append(Bend(distance, float(angle[i])))
    return result


def match_bends(reference, observed):
    """Commit only unique ordered matches, using the observed prefix and stored reference."""
    matches, updates = [], []
    last_reference = -1
    for found in observed:
        possibles = []
        for index in range(last_reference + 1, len(reference)):
            stored = reference[index]
            if (abs(stored.metres - found.metres) > max(6., .18 * found.metres)
                    or abs(stored.degrees - found.degrees) > 25.):
                continue
            if matches:
                ref_last, observed_last = matches[-1]
                run = found.metres - observed_last.metres
                if run < MIN_LEG_M or not .8 <= (stored.metres - ref_last.metres) / run <= 1.2:
                    continue
            possibles.append((index, stored))
        if len(possibles) != 1:
            continue
        last_reference, stored = possibles[0]
        matches.append((stored, found))
        if len(matches) >= 3:
            spans = np.diff(np.array([(a.metres, b.metres) for a, b in matches[-3:]]), axis=0)
            ratios = spans[:, 0] / spans[:, 1]
            if np.ptp(ratios) <= .08:
                scale = float(np.clip(np.median(ratios), .90, 1.10))
                updates.append(dict(apply_after_m=found.metres + CONFIRM_M, multiplier=scale))
    return matches, updates


def calibrate(reference, raw, visual):
    ref_bends, observed_bends = bends(reference), bends(raw)
    matches, updates = match_bends(ref_bends, observed_bends)
    arc = distance_along(raw)
    steps = np.diff(visual)
    multipliers = np.ones(len(steps))
    for change in updates:
        multipliers[arc[:-1] >= change["apply_after_m"]] = change["multiplier"]
    if np.all(multipliers == 1.):
        corrected = visual.copy()
    else:
        corrected = np.r_[visual[0], visual[0] + np.cumsum(steps*multipliers)]
    stats = dict(reference_bends=[vars(b) for b in ref_bends], observed_bends=[vars(b) for b in observed_bends],
                 matched_bends=[dict(reference=vars(a), observed=vars(b)) for a, b in matches], updates=updates,
                 adjusted_steps=int(np.sum(multipliers != 1.)))
    return corrected, stats


def read_trace(path):
    ref, raw, visual = [], [], []
    for line in path.read_text(encoding="utf-8-sig").splitlines():
        tag, *fields = line.split("\t")
        if tag == "reference":
            ref.append(complex(*map(float, fields)))
        elif tag == "live_point":
            raw.append(complex(*map(float, fields[1:3])))
            visual.append(complex(*map(float, fields[3:5])))
    if len(ref) < 2 or len(raw) < 2:
        raise ValueError(f"Missing reference or live points in {path.name}")
    return tuple(np.array(points) for points in (ref, raw, visual))


def score(path):
    reference, raw, visual = read_trace(path)
    adjusted, stats = calibrate(reference, raw, visual)
    arc = {key: distance_along(track) for key, track in (("baseline", visual), ("candidate", adjusted))}
    ref_arc = distance_along(reference)
    common = np.arange(10., min(ref_arc[-1], *(x[-1] for x in arc.values())), 1.)
    expected = np.interp(common, ref_arc, reference)
    for key, track in (("baseline", visual), ("candidate", adjusted)):
        delta = np.interp(common, arc[key], track) - expected
        stats[key] = dict(endpoint_gap_m=float(abs(track[-1]-reference[-1])),
                          route_agreement_rmse_m=float(np.sqrt(np.mean(abs(delta)**2))) if len(common) else None)
    if len(stats["matched_bends"]) == 1:
        marker = stats["matched_bends"][0]
        observed_m = marker["observed"]["metres"]
        stored_m = marker["reference"]["metres"]
        observed_xy = np.interp(observed_m, distance_along(raw), visual)
        stored_xy = np.interp(stored_m, ref_arc, reference)
        offset = stored_xy - observed_xy
        # Conditional only: the archives have no independent observation of this marker.
        stats["hypothetical_confirmed_anchor"] = dict(observed_m=observed_m, stored_m=stored_m,
            translation_m=float(abs(offset)), endpoint_gap_m=float(abs(visual[-1]+offset-reference[-1])))
    return stats | {"sampled_metres": len(common)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("traces", nargs="+", type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    result = {path.stem: score(path) for path in args.traces}
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    for session, item in result.items():
        print(session, f"{len(item['matched_bends'])} matched bends, {item['adjusted_steps']} adjusted steps",
              item["baseline"], item["candidate"], item.get("hypothetical_confirmed_anchor"))


if __name__ == "__main__":
    main()
