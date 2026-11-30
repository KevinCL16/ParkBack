"""Compare the archived ParkBack navigators only when their route and live inputs match."""

from collections import Counter
import hashlib
import json
import math
from pathlib import Path


HERE = Path(__file__).resolve().parent
CORPUS = HERE.parent / "final-corpus/report.json"
VERSIONS = ("0.6.4", "0.6.9")


def read(path):
    evidence, ticks = [], []
    for line in path.read_text(encoding="utf-8-sig").splitlines():
        tag, *fields = line.split("\t")
        if tag != "NAV":
            evidence.append(line)
            continue
        timestamp, steps, skipped, progress, remaining, lateral, arrived, status = fields
        ticks.append(dict(timestamp_ns=int(timestamp), steps=int(steps), skipped=int(skipped),
                          progress_m=float(progress), remaining_m=float(remaining), lateral_m=float(lateral),
                          near_car=arrived == "true", status=status))
    input_times = [int(row.split("\t", 2)[1]) for row in evidence if row.startswith("STATE\t")]
    if not ticks or input_times != [tick["timestamp_ns"] for tick in ticks]:
        raise ValueError(f"Missing per-tick navigator inputs in {path.name}")
    if not any(row.startswith("NODE\t") for row in evidence):
        raise ValueError(f"Missing reference-route nodes in {path.name}")
    return evidence, ticks


def measure(ticks, arrival_s):
    if any(current["progress_m"] < previous["progress_m"] for previous, current in zip(ticks, ticks[1:])):
        raise ValueError("Matcher regressed its route progress")
    prompts = [tick["timestamp_ns"] / 1e9 for tick in ticks if tick["near_car"]]
    directions = Counter(tick["status"] for tick in ticks)
    recovered = [tick for tick in ticks if tick["status"].startswith("路线进度已重新匹配")]
    return dict(ticks=len(ticks), remaining_m=ticks[-1]["remaining_m"], last_cross_track_m=ticks[-1]["lateral_m"],
                recoveries=len(recovered), first_recovery_s=recovered[0]["timestamp_ns"] / 1e9 if recovered else None,
                near_car_ticks=len(prompts), first_near_car_s=min(prompts) if prompts else None,
                near_car_ticks_before_arrival=sum(t < arrival_s for t in prompts) if arrival_s is not None else None,
                paused_ticks=sum(value for key, value in directions.items() if key.startswith("Guidance paused")),
                left_prompt_ticks=sum(value for key, value in directions.items() if key.startswith("Turn left")),
                right_prompt_ticks=sum(value for key, value in directions.items() if key.startswith("Turn right")))


def final_position_separation(evidence):
    last_node = next(row for row in reversed(evidence) if row.startswith("NODE\t"))
    last_state = next(row for row in reversed(evidence) if row.startswith("STATE\t"))
    node = [float.fromhex(value) for value in last_node.split("\t")[1:3]]
    end = [float.fromhex(value) for value in last_state.split("\t")[2:4]]
    return math.dist(node, end)


def main():
    recordings = json.loads(CORPUS.read_text(encoding="utf-8"))["recordings"]
    pairs, missing = {}, []
    for returned, session in recordings.items():
        linked = session["link"]
        if not linked:
            continue
        if linked not in recordings:
            missing.append(dict(returned=returned, linked=linked))
            continue
        short = returned.split("-")[0]
        source = {version: HERE / f"{short}-{version}.tsv" for version in VERSIONS}
        before, old = read(source[VERSIONS[0]])
        after, new = read(source[VERSIONS[1]])
        keys = ("timestamp_ns", "steps", "skipped")
        if before != after or [[tick[k] for k in keys] for tick in old] != [[tick[k] for k in keys] for tick in new]:
            raise ValueError(f"Archived navigators saw different route, positions, or timing in {short}")
        marks = session["marks"]["stationary"]
        arrival = marks[-1] if marks else None
        pairs[short] = dict(outbound=linked, returned=returned, arrival_mark_s=arrival,
                            gps_fixes_in_archives=recordings[linked]["gps_fixes"] + session["gps_fixes"],
                            identical_reference_and_live_inputs=True, final_imu_endpoint_gap_m=final_position_separation(before),
                            versions={"0.6.4": measure(old, arrival), "0.6.9": measure(new, arrival)},
                            trace_sha256={ver: hashlib.sha256(path.read_bytes()).hexdigest() for ver, path in source.items()})
    report = dict(pairs=pairs, missing_linked_recordings=missing, gps_used_by_replay=False,
                  arrival_marked_pairs=sum(p["arrival_mark_s"] is not None for p in pairs.values()),
                  matched_input_ticks=sum(p["versions"]["0.6.9"]["ticks"] for p in pairs.values()))
    (HERE / "report.json").write_text(json.dumps(report, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    for key, pair in pairs.items():
        a, b = pair["versions"].values()
        print(f"{key}: {a['ticks']} matched frames, remaining {a['remaining_m']:.2f} -> {b['remaining_m']:.2f} m"
              f", recoveries {a['recoveries']} -> {b['recoveries']}, near-car {a['near_car_ticks']} -> {b['near_car_ticks']}")


if __name__ == "__main__":
    main()
