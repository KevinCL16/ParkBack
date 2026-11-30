"""Relative barometric height (baro_delta_v1), shared specification with Android.

No floor heights, floor labels, GPS, ground-truth accuracy claim or learned model.
"""
import numpy as np
import pandas as pd


def altitude(pressure_hpa):
    return 44330.0 * (1 - (np.asarray(pressure_hpa) / 1013.25) ** (1 / 5.255))


def relative_height(recording, height_scale=None):
    if height_scale is None:
        height_scale = recording.metadata.get("imu_calibration", {}).get("height_scale", 1.0)
    if not np.isfinite(height_scale) or not 0.5 <= height_scale <= 2:
        raise ValueError("Height scale must be finite and within 0.5–2.0")
    samples = recording.events[recording.events.sensor_type == "pressure"]
    calibration, points, warnings = [], [], []
    first_ns = last_ns = reference = filtered = None
    for row in samples.itertuples():
        time_ns, pressure = int(row.timestamp_ns), row.value_0
        if not np.isfinite(pressure) or not 0 < pressure <= 2000:
            warnings.append("Invalid pressure ignored")
            continue
        previous_ns, last_ns = last_ns, time_ns
        if first_ns is None:
            first_ns = time_ns
        if reference is None:
            if previous_ns is not None and time_ns - previous_ns > 2_000_000_000:
                calibration.clear()
                first_ns = time_ns
                warnings.append("Pressure gap reset baseline calibration")
            if len(calibration) < 1024:
                calibration.append(pressure)
            if time_ns - first_ns < 3_000_000_000 or len(calibration) < 3:
                continue
            reference = filtered = float(np.median(calibration))
            points.append((time_ns, 0.0, False))
            calibration.clear()
            continue
        seconds = (time_ns - previous_ns) / 1e9
        gap = seconds > 2
        if gap:
            warnings.append("Pressure gap >2 s: trace has a break")
            filtered = pressure
        else:
            filtered += (1 - np.exp(-seconds)) * (pressure - filtered)
        points.append((time_ns, height_scale * float(altitude(filtered) - altitude(reference)), gap))
    frame = pd.DataFrame(points, columns=["timestamp_ns", "relative_height_m", "break_before"])
    if len(frame):
        frame["timestamp_ns"] = frame.timestamp_ns.astype(np.int64)
        frame["elapsed_s"] = (frame.timestamp_ns - recording.metadata["start_elapsed_realtime_ns"]) / 1e9
    else:
        frame["elapsed_s"] = pd.Series(dtype=float)
    summary = {"algorithm": "baro_delta_v1", "baseline_window_s": 3, "smoothing_tau_s": 1,
               "max_pressure_gap_s": 2, "requires_floor_height": False,
               "calibrated": reference is not None, "reference_pressure_hpa": reference,
               "sample_count": len(samples), "output_points": len(frame),
               "final_relative_height_m": float(frame.relative_height_m.iloc[-1]) if len(frame) else None,
               "warnings": list(dict.fromkeys(warnings))}
    if reference is None:
        summary["warnings"].append("No usable 3-second pressure baseline; height unavailable")
    return frame, summary


def reverse_reference(height):
    if height.empty:
        return pd.DataFrame(columns=["reverse_elapsed_s", "relative_height_m", "break_before"])
    points = height.iloc[::-1].copy().reset_index(drop=True)
    points["reverse_elapsed_s"] = (int(height.timestamp_ns.iloc[-1]) - points.timestamp_ns) / 1e9
    points["relative_height_m"] -= float(height.relative_height_m.iloc[-1])
    points["break_before"] = [False] + height.break_before.iloc[1:].iloc[::-1].tolist()
    return points[["reverse_elapsed_s", "relative_height_m", "break_before"]]
