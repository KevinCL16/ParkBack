"""Fit three-axis IMU/barometer calibration using development GPS references."""

import argparse
import json
from pathlib import Path
import sys

import numpy as np

if __package__:
    from .gps_compare import accepted_gps_fixes, fit_to_gps
    from .height import relative_height
    from .pdr import Recording, RecordingError, load_recording, reconstruct
else:
    from gps_compare import accepted_gps_fixes, fit_to_gps
    from height import relative_height
    from pdr import Recording, RecordingError, load_recording, reconstruct


BASELINE_M = 0.70
PROFILE_SCHEMA = "parkback.imu-3d.v1"


def session_id(recording):
    value = recording.metadata.get("session_id")
    if not isinstance(value, str) or not value.strip():
        raise RecordingError("A session ID is required to enforce separate calibration and evaluation recordings.")
    return value


def imu_recording(recording):
    # Reconstruction receives IMU events and metadata only, including during evaluation.
    metadata = {key: value for key, value in recording.metadata.items() if key not in {"gps", "imu_calibration"}}
    return Recording(recording.events, metadata)


def imu_track(recording, step_length_m, step_source):
    track, _ = reconstruct(imu_recording(recording), step_length=step_length_m, step_source=step_source)
    return track.elapsed_s.to_numpy(), track.east_m.to_numpy() + 1j * track.north_m.to_numpy()


def vertical_samples(height, fixes, gps_times, max_vertical_accuracy_m):
    if height.empty or "altitude_wgs84_m" not in fixes or height.break_before.any():
        return None
    accuracy = fixes.vertical_accuracy_m.to_numpy()
    gps = fixes.altitude_wgs84_m.to_numpy()
    times = height.elapsed_s.to_numpy()
    usable = np.isfinite(gps) & np.isfinite(accuracy) & (accuracy <= max_vertical_accuracy_m)
    usable &= (gps_times >= times[0]) & (gps_times <= times[-1])
    if usable.sum() < 6:
        return None
    gps = gps[usable]
    barometer = np.interp(gps_times[usable], times, height.relative_height_m)
    accuracy = accuracy[usable]
    if np.ptp(barometer) < 8 or np.ptp(gps) < max(8, 2 * np.median(accuracy)):
        return None
    return barometer, gps, accuracy, gps_times[usable]


def fit_profile(recordings, step_source="detector", max_accuracy_m=8.0, max_vertical_accuracy_m=5.0):
    if step_source not in {"detector", "accelerometer"}:
        raise RecordingError("Use the same explicit step source for calibration, evaluation and deployment.")
    if not np.isfinite(max_vertical_accuracy_m) or max_vertical_accuracy_m <= 0:
        raise RecordingError("Vertical accuracy limit must be positive and finite.")
    samples = []
    seen = set()
    for recording in recordings:
        identifier = session_id(recording)
        if identifier in seen:
            raise RecordingError(f"Duplicate calibration session: {identifier}")
        seen.add(identifier)
        times, positions = imu_track(recording, BASELINE_M, step_source)
        fixes, indices, gps_times, gps, accuracy = accepted_gps_fixes(recording, max_accuracy_m)
        imu = np.interp(gps_times, times, positions)
        if np.max(abs(gps - gps[0])) < 20 or np.max(abs(imu - imu[0])) < 10:
            raise RecordingError(f"Calibration session {identifier} needs more walking distance with usable GPS.")
        scale, _ = fit_to_gps(imu, gps, accuracy)
        if not 0.5 <= abs(scale) <= 2.0:
            raise RecordingError(f"Implausible step scale in calibration session {identifier}.")
        sample = {"session_id": identifier,
                        "route_id": recording.metadata.get("return_reference_session_id") or identifier,
                        "gps_fixes": len(gps),
                        "step_length_m": float(abs(scale) * BASELINE_M),
                        "heading_offset_deg": float(-np.degrees(np.angle(scale))),
                        "synthetic": recording.metadata["synthetic"]}
        height, _ = relative_height(imu_recording(recording))
        vertical = vertical_samples(height, fixes.iloc[indices], gps_times, max_vertical_accuracy_m)
        if vertical is not None:
            barometer, reference, uncertainty, _ = vertical
            weights = 1 / np.maximum(uncertainty, 1) ** 2
            x = barometer - np.average(barometer, weights=weights)
            y = reference - np.average(reference, weights=weights)
            height_scale = float(np.sum(weights * x * y) / np.sum(weights * x ** 2))
            if not 0.5 <= height_scale <= 2:
                raise RecordingError(f"Implausible barometric scale in calibration session {identifier}.")
            sample.update(height_scale=height_scale, vertical_fixes=len(reference))
        samples.append(sample)
    if not samples:
        raise RecordingError("Supply at least one development recording with GPS.")
    if len({sample["synthetic"] for sample in samples}) != 1:
        raise RecordingError("Keep synthetic and field calibration sessions separate.")
    height_scales = [s["height_scale"] for s in samples if "height_scale" in s]
    if not height_scales:
        raise RecordingError("No usable altitude calibration. Use 0.6.1 GPS capture on an open-sky slope "
                             "with a meaningful elevation change and good vertical accuracy.")
    angles = np.deg2rad([s["heading_offset_deg"] for s in samples])
    heading = np.angle(np.mean(np.exp(1j * angles)))
    if np.any(np.abs(np.angle(np.exp(1j * (angles - heading)))) > np.deg2rad(35)):
        raise RecordingError("Heading offsets disagree by route; a shared offset is not supported by these walks.")
    return {"schema": PROFILE_SCHEMA, "step_length_m": float(np.median([s["step_length_m"] for s in samples])),
            "heading_offset_deg": float(np.degrees(heading)), "height_scale": float(np.median(height_scales)),
            "step_source": step_source, "max_accuracy_m": max_accuracy_m,
            "max_vertical_accuracy_m": max_vertical_accuracy_m,
            "synthetic": samples[0]["synthetic"], "calibration_sessions": samples}


def validate_profile(profile, recording):
    if profile.get("schema") != PROFILE_SCHEMA:
        raise RecordingError("Unrecognized IMU calibration profile.")
    step_length = profile["step_length_m"]
    if not np.isfinite(step_length) or not 0.35 <= step_length <= 1.4:
        raise RecordingError("Invalid step length in the calibration profile.")
    if profile["synthetic"] != recording.metadata["synthetic"]:
        raise RecordingError("Keep synthetic and field calibration separate.")
    if (not np.isfinite(profile["heading_offset_deg"]) or abs(profile["heading_offset_deg"]) > 180
            or not np.isfinite(profile["height_scale"]) or not 0.5 <= profile["height_scale"] <= 2):
        raise RecordingError("Invalid heading offset or vertical scale.")


def apply_profile(recording, profile, start_altitude_wgs84_m=None):
    validate_profile(profile, recording)
    imu = imu_recording(recording)
    track, _ = reconstruct(imu, step_length=profile["step_length_m"], step_source=profile["step_source"],
                           heading_offset_deg=profile["heading_offset_deg"])
    height, _ = relative_height(imu, profile["height_scale"])
    if start_altitude_wgs84_m is not None:
        if not np.isfinite(start_altitude_wgs84_m):
            raise RecordingError("Known start altitude must be finite.")
        height["altitude_wgs84_m"] = height.relative_height_m + start_altitude_wgs84_m
    return track, height


def evaluate(recordings, profile):
    seen = {item["session_id"] for item in profile["calibration_sessions"]}
    calibration_routes = {item["route_id"] for item in profile["calibration_sessions"]}
    results = []
    for recording in recordings:
        identifier = session_id(recording)
        route_id = recording.metadata.get("return_reference_session_id") or identifier
        if identifier in seen or route_id in calibration_routes:
            raise RecordingError(f"Calibration/evaluation reuse or duplicate evaluation session: {identifier}")
        seen.add(identifier)
        step_source = profile["step_source"]
        baseline_times, baseline = imu_track(recording, BASELINE_M, step_source)
        track, height = apply_profile(recording, profile)
        calibrated = track.east_m.to_numpy() + 1j * track.north_m.to_numpy()
        fixes, indices, gps_times, gps, _ = accepted_gps_fixes(recording, profile["max_accuracy_m"])
        gps -= gps[0]
        base = np.interp(gps_times, baseline_times, baseline)
        candidate = np.interp(gps_times, track.elapsed_s, calibrated)
        base -= base[0]
        candidate -= candidate[0]
        # Use a common translation only so that the evaluation does not erase heading error.
        beyond = np.flatnonzero(abs(gps) >= 10)
        if not len(beyond) or abs(base[beyond[0]]) < 3 or abs(candidate[beyond[0]]) < 3:
            raise RecordingError(f"Evaluation session {identifier} needs a longer usable reference track.")
        anchor = int(beyond[0])
        def errors(track):
            residual = abs(track[1:] - gps[1:])
            heading_error = abs(np.degrees(np.angle(gps[anchor] / track[anchor])))
            return {"rmse_m": float(np.sqrt(np.mean(residual ** 2))), "last_fix_error_m": float(residual[-1]),
                    "last_fix_displacement_error_m": float(abs(abs(track[-1]) - abs(gps[-1]))),
                    "first_displacement_heading_error_deg": float(heading_error)}

        result = {"session_id": identifier, "usable_gps_fixes": len(gps), "scored_fixes": len(gps) - 1,
                  "baseline_0_70m": errors(base), "calibrated_imu": errors(candidate)}
        baseline_height, _ = relative_height(imu_recording(recording))
        vertical = vertical_samples(baseline_height, fixes.iloc[indices], gps_times,
                                    profile["max_vertical_accuracy_m"])
        result["vertical"] = None
        if vertical is not None:
            barometer, reference, _, vertical_times = vertical
            estimate = np.interp(vertical_times, height.elapsed_s, height.relative_height_m)
            residual = (barometer - barometer[0])[1:]
            expected = (reference - reference[0])[1:]
            result["vertical"] = {
                "scored_fixes": len(expected),
                "baseline_rmse_m": float(np.sqrt(np.mean((residual - expected) ** 2))),
                "calibrated_rmse_m": float(np.sqrt(np.mean(((estimate - estimate[0])[1:] - expected) ** 2))),
            }
        results.append(result)
    if not results:
        raise RecordingError("Supply at least one separate evaluation recording.")
    return {"profile": profile, "evaluation_sessions": results,
            "metric": "GPS agreement relative to the first overlapping fix, without fitting evaluation heading or scale. "
                      "GPS does not enter either reconstruction."}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    for name in ("fit", "evaluate", "apply"):
        sub = commands.add_parser(name)
        sub.add_argument("recordings", type=Path, nargs=1 if name == "apply" else "+")
        sub.add_argument("--output", type=Path, required=True)
        if name == "fit":
            sub.add_argument("--step-source", choices=["detector", "accelerometer"], default="detector")
            sub.add_argument("--max-accuracy", type=float, default=8.0)
            sub.add_argument("--max-vertical-accuracy", type=float, default=5.0)
        else:
            sub.add_argument("--profile", type=Path, required=True)
        if name == "apply":
            sub.add_argument("--start-altitude-wgs84-m", type=float)
    args = parser.parse_args(argv)
    try:
        recordings = (load_recording(path) for path in args.recordings)
        if args.command == "fit":
            result = fit_profile(recordings, args.step_source, args.max_accuracy, args.max_vertical_accuracy)
        else:
            profile = json.loads(args.profile.read_text(encoding="utf-8"))
            if args.command == "apply":
                track, height = apply_profile(next(recordings), profile, args.start_altitude_wgs84_m)
                args.output.mkdir(parents=True, exist_ok=True)
                track.to_csv(args.output / "trajectory.csv", index=False)
                height.to_csv(args.output / "height.csv", index=False)
                print(f"Saved GPS-free reconstruction to {args.output}")
                return 0
            result = evaluate(recordings, profile)
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
        print(json.dumps(result, indent=2))
    except (OSError, ValueError, KeyError, TypeError) as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
