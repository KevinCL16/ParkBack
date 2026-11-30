"""Check whether field archives satisfy the existing GPS height-scale calibration gate."""

import argparse
import json
from pathlib import Path

import numpy as np

from .calibrate_imu import imu_recording, vertical_samples
from .gps_compare import accepted_gps_fixes
from .height import relative_height
from .pdr import RecordingError, load_recording


MAX_HORIZONTAL_ACCURACY_M = 8.0
MAX_VERTICAL_ACCURACY_M = 5.0


def audit_recording(recording):
    height, pressure = relative_height(imu_recording(recording))
    pressure_span = float(np.ptp(height.relative_height_m.to_numpy())) if len(height) else None
    result = dict(route_group=recording.metadata.get("return_reference_session_id") or recording.metadata["session_id"],
                  linked_outbound=recording.metadata.get("return_reference_session_id"),
                  start_to_end_pressure_m=pressure["final_relative_height_m"],
                  pressure_samples=pressure["sample_count"], pressure_points=len(height),
                  pressure_span_m=pressure_span, pressure_breaks=int(height.break_before.sum()),
                  gps_fixes=0, raw_vertical_fixes=0, horizontal_quality_fixes=0,
                  overlapping_quality_vertical_fixes=0, overlapping_pressure_span_m=None,
                  overlapping_gps_span_m=None, calibration_gate=False, status="gps_absent")
    if recording.gps is None or recording.gps.empty:
        return result
    result.update(gps_fixes=len(recording.gps), status="altitude_columns_absent")
    if "altitude_wgs84_m" not in recording.gps:
        return result
    result["raw_vertical_fixes"] = int((recording.gps.altitude_wgs84_m.notna()
                                        & recording.gps.vertical_accuracy_m.notna()).sum())
    try:
        fixes, indices, gps_times, _, _ = accepted_gps_fixes(recording, MAX_HORIZONTAL_ACCURACY_M)
    except RecordingError as exc:
        result.update(status="horizontal_reference_unavailable", detail=str(exc))
        return result
    result["horizontal_quality_fixes"] = len(indices)
    if height.empty or result["pressure_breaks"]:
        result["status"] = "pressure_unavailable_or_interrupted"
        return result

    accepted = fixes.iloc[indices]
    accuracy = accepted.vertical_accuracy_m.to_numpy()
    gps_height = accepted.altitude_wgs84_m.to_numpy()
    overlapping = np.isfinite(gps_height) & np.isfinite(accuracy) & (accuracy <= MAX_VERTICAL_ACCURACY_M)
    overlapping &= (gps_times >= height.elapsed_s.iloc[0]) & (gps_times <= height.elapsed_s.iloc[-1])
    result["overlapping_quality_vertical_fixes"] = int(overlapping.sum())
    if overlapping.any():
        estimated = np.interp(gps_times[overlapping], height.elapsed_s, height.relative_height_m)
        result.update(overlapping_pressure_span_m=float(np.ptp(estimated)),
                      overlapping_gps_span_m=float(np.ptp(gps_height[overlapping])),
                      median_vertical_accuracy_m=float(np.median(accuracy[overlapping])))
    passed = vertical_samples(height, accepted, gps_times, MAX_VERTICAL_ACCURACY_M) is not None
    result.update(calibration_gate=passed, status="eligible" if passed else "below_calibration_gate")
    return result


def audit(paths):
    sessions = {}
    for path in paths:
        recording = load_recording(path)
        session = recording.metadata["session_id"]
        if recording.metadata["synthetic"] or session in sessions:
            raise RecordingError(f"Expected a distinct real recording: {path.name}")
        sessions[session] = audit_recording(recording)
    paired = []
    for returned, session in sessions.items():
        linked = session["linked_outbound"]
        if linked not in sessions:
            continue
        outbound = sessions[linked]["start_to_end_pressure_m"]
        back = session["start_to_end_pressure_m"]
        if outbound is not None and back is not None:
            paired.append(dict(outbound=linked, returned=returned, outbound_m=outbound, return_m=back,
                               forward_plus_reverse_m=outbound + back,
                               gps_in_either_archive=bool(sessions[linked]["gps_fixes"] or session["gps_fixes"])))
    groups = sorted({row["route_group"] for row in sessions.values() if row["calibration_gate"]})
    return dict(sessions=sessions, paired_pressure_checks=paired, eligible_route_groups=groups,
                independent_validation_possible=len(groups) >= 2)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("recordings", type=Path, nargs="+")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    report = audit(args.recordings)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    print(f"{len(report['sessions'])} field sessions, {len(report['eligible_route_groups'])} eligible route groups")


if __name__ == "__main__":
    main()
