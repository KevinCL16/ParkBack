"""Compare instantaneous orientation with per-step circular heading averages."""

import argparse
import json
from pathlib import Path

import numpy as np

from .final_corpus import read_baseline, trajectory_rmse
from .gps_compare import accepted_gps_fixes
from .pdr import load_recording, rotation_headings


METHODS = {"centered": (-0.20, 0.20), "trailing": (-0.40, 0.0), "step_interval": (-1.0, 0.0)}


def alternatives(rows, orientation_ns, heading):
    time_ns = np.array([row[0] for row in rows], dtype=np.int64)
    original = np.array([row[1] for row in rows])
    deltas = np.diff(original)
    origin = time_ns[0]
    ts = (time_ns[1:] - origin) / 1e9
    orientations = (orientation_ns - origin) / 1e9
    unwrapped = np.unwrap(heading)
    reference = np.interp(ts, orientations, unwrapped)
    interval = np.clip(np.diff(time_ns) / 1e9, .30, .75)
    predictions = {"original": original}
    for method, (low, high) in METHODS.items():
        offsets = np.linspace(low, high, 9)
        query = ts[:, None] + offsets * (interval[:, None] if method == "step_interval" else 1.)
        angles = np.interp(query, orientations, unwrapped)
        right = np.searchsorted(orientations, query, side="left").clip(0, len(orientations)-1)
        left = (right-1).clip(0, len(orientations)-1)
        valid = (query >= orientations[0]) & (query <= orientations[-1])
        valid &= (orientations[right] - orientations[left] <= .25)
        average = np.angle(np.mean(np.exp(1j * angles), axis=1))
        shift = np.where(valid.all(axis=1), average-reference, 0.)
        predictions[method] = np.r_[original[0], original[0] + np.cumsum(deltas * np.exp(-1j*shift))]
    return time_ns, predictions


def constant_errors(estimate, truth):
    """A diagnostic lower bound from fitting the same GPS walk being scored."""
    joint = np.vdot(estimate, truth) / np.vdot(estimate, estimate).real
    scale = max(.01, joint.real)
    rotation = np.exp(1j * np.angle(joint))
    def rmse(transformed):
        return float(np.sqrt(np.mean(np.abs(transformed - truth) ** 2)))
    return dict(as_recorded_m=rmse(estimate), length_only_m=rmse(estimate * scale),
                angle_only_m=rmse(estimate * rotation), length_and_angle_m=rmse(estimate * joint),
                best_joint_length_multiplier=float(abs(joint)),
                best_clockwise_deg=float(-np.rad2deg(np.angle(joint))))


def audit(paths, baseline):
    tracks = read_baseline(baseline)
    reports, predictions, scored = {}, {}, {}
    for path in paths:
        recording = load_recording(path)
        metadata = recording.metadata
        session = metadata["session_id"]
        if metadata["synthetic"] or session in reports:
            raise ValueError(f"Expected distinct real recordings: {path.name}")
        orientation_ns, heading = rotation_headings(recording.events)
        times, predicted = alternatives(tracks[session], orientation_ns, heading)
        link = metadata.get("return_reference_session_id")
        entry = dict(reference=link, reconstructed_points=len(times),
                     imu_endpoints={name: [float(track[-1].real), float(track[-1].imag)]
                                    for name, track in predicted.items()})
        predictions[session] = predicted
        reports[session] = entry
        if recording.gps is None:
            continue
        _, _, gps_t, gps, _ = accepted_gps_fixes(recording)
        origin = metadata["start_elapsed_realtime_ns"]
        imu_t = (times-origin)/1e9
        marks = recording.events[recording.events.sensor_type == "annotation"]
        walking = marks.loc[marks.annotation == "walking", "timestamp_ns"]
        arrival = marks.loc[marks.annotation == "stationary", "timestamp_ns"]
        if len(walking) and len(arrival):
            first = (int(walking.iloc[0])-origin)/1e9
            last = (int(arrival.iloc[-1])-origin)/1e9
            entry["gps_alignment"] = "prewalk_translation"
            entry["gps_scores"] = {key: trajectory_rmse(imu_t, track, gps_t, gps, first, last)
                                    for key, track in predicted.items()}
            score = (gps_t >= first) & (gps_t <= last)
            recent = gps[gps_t < first][-3:]
            anchor = np.median(recent.real) + 1j * np.median(recent.imag)
            estimate = np.interp(gps_t[score], imu_t, predicted["original"]) - np.interp(first, imu_t, predicted["original"])
            truth = gps[score] - anchor
        else:
            score = (gps_t >= imu_t[0]) & (gps_t <= imu_t[-1])
            entry["gps_alignment"] = "first_overlap_translation"
            result = {}
            for key, track in predicted.items():
                imu = np.interp(gps_t[score], imu_t, track)
                residual = np.abs((imu-imu[0]) - (gps[score]-gps[score][0]))
                result[key] = dict(n=len(residual)-1, rmse_m=float(np.sqrt(np.mean(residual[1:]**2))),
                                   terminal_m=float(residual[-1]), imu_start_end_m=float(abs(track[-1])))
            entry["gps_scores"] = result
            imu = np.interp(gps_t[score], imu_t, predicted["original"])
            estimate = (imu-imu[0])[1:]
            truth = (gps[score]-gps[score][0])[1:]
        if len(truth) and np.vdot(estimate, estimate).real > 0:
            entry["retrospective_constant_error"] = constant_errors(estimate, truth)
            scored[session] = (estimate, truth, link or session)
    for session, (estimate, truth, group) in scored.items():
        dev = [reports[other]["retrospective_constant_error"] for other, (_, _, source) in scored.items()
               if source != group]
        if dev:
            length = float(np.clip(np.median([row["best_joint_length_multiplier"] for row in dev]), .85, 1.15))
            angle = float(np.clip(np.median([row["best_clockwise_deg"] for row in dev]), -15, 15))
            corrected = estimate * length * np.exp(-1j*np.deg2rad(angle))
            reports[session]["cross_route_constant_calibration"] = dict(
                training_recordings=len(dev), length_multiplier=length, clockwise_deg=angle,
                rmse_m=float(np.sqrt(np.mean(np.abs(corrected-truth)**2))))
    pairs = {}
    for session, result in reports.items():
        outbound = result["reference"]
        if outbound in predictions:
            pairs[session] = {key: float(abs(predictions[session][key][-1] + predictions[outbound][key][-1]))
                              for key in predictions[session]}
    return dict(methods=METHODS, sessions=reports, paired_endpoint_gaps_m=pairs)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("recordings", type=Path, nargs="+")
    parser.add_argument("--baseline", type=Path, default=Path("results/final-corpus/android.tsv"))
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    result = audit(args.recordings, args.baseline)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, indent=2, allow_nan=False)+"\n", encoding="utf-8")
    for session, row in result["sessions"].items():
        if row.get("gps_scores"):
            print(session[:8], {key: round(values["rmse_m"], 3) for key, values in row["gps_scores"].items()})
    print("paired endpoint gaps", {key[:8]: {arm: round(m, 3) for arm, m in scores.items()}
                                  for key, scores in result["paired_endpoint_gaps_m"].items()})


if __name__ == "__main__":
    main()
