"""Reproduce the ParkBack 0.6.1 paired GPS-reference diagnosis."""

import argparse
import hashlib
import json
from pathlib import Path
import sys

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np
import pandas as pd

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from analysis.calibrate_imu import fit_profile, imu_recording
from analysis.check_recording import inspect
from analysis.gps_compare import accepted_gps_fixes, local_gps
from analysis.height import relative_height
from analysis.pdr import RecordingError, load_recording, reconstruct


def rmse(values):
    return float(np.sqrt(np.mean(abs(values) ** 2)))


def bearing(displacement):
    return float(np.degrees(np.angle(1j * displacement.conjugate())) % 360)


def chord_sum(times, positions):
    # Use the same cadence for GPS and PDR to reduce the influence of per-second GPS jitter.
    sample = np.r_[np.arange(times[0], times[-1], 10.), times[-1]]
    return float(np.sum(abs(np.diff(np.interp(sample, times, positions)))))


def leg(recording, fixes, times, gps, path):
    meta = recording.metadata
    duration = meta["duration_ns"] / 1e9
    # Both reconstructions read the same sensor events, with GPS withheld.
    imu = imu_recording(recording)
    imu.metadata["imu_calibration"] = meta["imu_calibration"]
    frame, actual_summary = reconstruct(imu, step_source="detector", length_mode="recorded")
    fixed, _ = reconstruct(imu, step_source="detector", step_length=.7)
    np.testing.assert_array_equal(frame.timestamp_ns, fixed.timestamp_ns)
    raw = frame.east_m.to_numpy() + 1j * frame.north_m.to_numpy()
    fixed_raw = fixed.east_m.to_numpy() + 1j * fixed.north_m.to_numpy()
    points = np.interp(times, frame.elapsed_s, raw)
    fixed_points = np.interp(times, fixed.elapsed_s, fixed_raw)
    translate = lambda track: track - track[0] + gps[0]
    actual, fixed_070 = translate(points), translate(fixed_points)

    def horizontal(track):
        residual = track - gps
        displacement = track[-1] - track[0]
        return {"rmse_m": rmse(residual[1:]), "last_fix_error_m": float(abs(residual[-1])),
                "last_fix_error_east_m": float(residual[-1].real), "last_fix_error_north_m": float(residual[-1].imag),
                "displacement_m": float(abs(displacement)), "bearing_deg": bearing(displacement),
                "bearing_error_deg": float((bearing(displacement) - bearing(gps[-1] - gps[0]) + 180) % 360 - 180),
                "10s_chord_sum_m": chord_sum(times, track)}

    sections = []
    for start in np.arange(times[0], times[-1] - 20, 20):
        a, b = [int(np.argmin(abs(times - t))) for t in [start, start + 20]]
        if abs(times[a] - start) > 1.5 or abs(times[b] - start - 20) > 1.5:
            continue
        displacement, imu_displacement = gps[b] - gps[a], actual[b] - actual[a]
        if abs(displacement) < 15:
            continue
        sections.append({"start_s": float(times[a]), "end_s": float(times[b]),
                         "gps_displacement_m": float(abs(displacement)), "imu_displacement_m": float(abs(imu_displacement)),
                         "gps_bearing_deg": bearing(displacement), "imu_bearing_deg": bearing(imu_displacement),
                         "bearing_error_deg": float((bearing(imu_displacement) - bearing(displacement) + 180) % 360 - 180),
                         "gps_endpoint_reported_horizontal_accuracy_m":
                             [float(fixes.horizontal_accuracy_m.iloc[i]) for i in (a, b)]})

    height, height_info = relative_height(imu)
    z, z_accuracy = fixes.altitude_wgs84_m.to_numpy(), fixes.vertical_accuracy_m.to_numpy()
    overlaps_height = (times >= height.elapsed_s.iloc[0]) & (times <= height.elapsed_s.iloc[-1])
    pressure = np.interp(times, height.elapsed_s, height.relative_height_m)
    usable_z = overlaps_height & np.isfinite(z) & np.isfinite(z_accuracy) & (z_accuracy <= 5)
    gps_relative_z, pressure_relative_z = np.full(len(times), np.nan), np.full(len(times), np.nan)
    vertical = {"gps_altitude_count": int(np.isfinite(z).sum()),
                "gps_vertical_accuracy_5m_or_better_with_pressure": int(usable_z.sum()),
                "median_reported_vertical_accuracy_m": float(np.nanmedian(z_accuracy)),
                "barometric_end_minus_start_m": height_info["final_relative_height_m"],
                "barometric_relative_span_m": float(np.ptp(height.relative_height_m)),
                "all_horizontal_accepted_gps_altitude_span_m": float(np.nanmax(z) - np.nanmin(z))}
    if usable_z.any():
        anchor = np.flatnonzero(usable_z)[0]
        gps_relative_z = np.where(usable_z, z - z[anchor], np.nan)
        pressure_relative_z = np.where(overlaps_height, pressure - pressure[anchor], np.nan)
    if usable_z.sum() >= 2:
        gps_z, baro_z = gps_relative_z[usable_z], pressure_relative_z[usable_z]
        vertical.update({"first_usable_s": float(times[usable_z][0]), "last_usable_s": float(times[usable_z][-1]),
                         "matched_gps_change_m": float(gps_z[-1]), "matched_barometric_change_m": float(baro_z[-1]),
                         "relative_agreement_rmse_m": rmse((baro_z - gps_z)[1:]),
                         "matched_gps_span_m": float(np.ptp(gps_z)), "matched_barometric_span_m": float(np.ptp(baro_z))})

    summary = {"session_id": meta["session_id"], "input_sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
               "app_version": meta["app_version"], "duration_s": duration,
               "recorded_imu_calibration": meta["imu_calibration"], "recorded_step_length": meta["step_length"],
               "live_diagnostics": meta["live_diagnostics"],
               "imu_steps": actual_summary["step_count"], "full_imu_path_m": actual_summary["distance_m"],
               "mean_imu_step_length_m": actual_summary["step_length_m"],
               "gps_total": len(recording.gps), "gps_accepted": len(gps), "gps_scored": len(gps) - 1,
               "first_gps_s": float(times[0]), "last_gps_s": float(times[-1]),
               "median_reported_horizontal_accuracy_m": float(fixes.horizontal_accuracy_m.median()),
               "gps_displacement_m": float(abs(gps[-1] - gps[0])), "gps_bearing_deg": bearing(gps[-1] - gps[0]),
               "gps_10s_chord_sum_m": chord_sum(times, gps), "recorded_pdr": horizontal(actual),
               "fixed_070_pdr": horizontal(fixed_070), "direction_windows": sections,
               "height": vertical, "sensor_checks": inspect(recording)}
    trace = pd.DataFrame({"elapsed_s": times, "gps_east_m": gps.real, "gps_north_m": gps.imag,
                          "imu_east_m": actual.real, "imu_north_m": actual.imag,
                          "gps_horizontal_accuracy_m": fixes.horizontal_accuracy_m.to_numpy(),
                          "imu_error_m": abs(actual - gps), "fixed_070_error_m": abs(fixed_070 - gps),
                          "gps_relative_height_m": gps_relative_z, "barometric_relative_height_m": pressure_relative_z})
    return summary, trace, raw[-1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("outbound", type=Path)
    parser.add_argument("returning", type=Path)
    args = parser.parse_args()
    recordings = [load_recording(p) for p in [args.outbound, args.returning]]
    out, ret = recordings
    assert ret.metadata["return_reference_session_id"] == out.metadata["session_id"]
    assert out.metadata.get("return_reference_session_id") is None
    for recording in recordings:
        assert recording.metadata["live_preview"]["step_source"] == "step_detector"
    accepted = [accepted_gps_fixes(r) for r in recordings]
    fixes = [all_fixes.iloc[indices] for all_fixes, indices, _, _, _ in accepted]
    together = local_gps(pd.concat(fixes))
    gps_legs = np.split(together, [len(fixes[0])])
    report = {"pair_verified": True, "baseline": "Recorded IMU with GPS withheld; fixed .70 m per-step control",
              "anchor": "Translate each IMU leg to first accepted GPS fix. No rotation or scale fitted for scoring.",
              "time_between_legs_s": (ret.metadata["start_elapsed_realtime_ns"] - out.metadata["end_elapsed_realtime_ns"]) / 1e9,
              "gps_start_end_closure_m": float(abs(gps_legs[0][0] - gps_legs[1][-1])),
              "gps_exit_join_m": float(abs(gps_legs[0][-1] - gps_legs[1][0])), "legs": {}}
    output = Path(__file__).resolve().parent
    fig, axes = plt.subplots(2, 2, figsize=(11, 9), layout="constrained")
    closures = []
    for i, (name, color, original) in enumerate(zip(["outbound", "return"], ["#286399", "#bd592c"],
                                                       [args.outbound, args.returning])):
        summary, trace, endpoint = leg(recordings[i], fixes[i], accepted[i][2], gps_legs[i], original)
        report["legs"][name] = summary
        closures.append(endpoint)
        trace.to_csv(output / f"{name}_residuals.csv", index=False)
        ax = axes[0, i]
        ax.plot(trace.gps_east_m, trace.gps_north_m, color="#454b50", label="Accepted GPS")
        ax.plot(trace.imu_east_m, trace.imu_north_m, color=color, label="Recorded IMU")
        ax.scatter(trace.gps_east_m.iloc[0], trace.gps_north_m.iloc[0], color="#222", marker="o", s=24, label="First fix")
        ax.set(title=name.capitalize(), xlabel="Relative east (m)", ylabel="Relative north (m)", aspect="equal")
        ax.legend()
        axes[1, 0].plot(trace.elapsed_s, trace.imu_error_m, color=color, label=name.capitalize())
        axes[1, 1].plot(trace.elapsed_s, trace.barometric_relative_height_m, color=color, label=f"{name} barometer")
        axes[1, 1].scatter(trace.elapsed_s, trace.gps_relative_height_m, color=color, alpha=.5, s=9,
                           marker="x", label=f"{name} GPS")
    report["full_imu_xy_closure_m"] = float(abs(sum(closures)))
    report["full_barometric_height_closure_m"] = sum(leg["height"]["barometric_end_minus_start_m"]
                                                   for leg in report["legs"].values())
    try:
        report["development_fit"] = fit_profile(recordings)
        report["development_fit_status"] = "Candidate from this pair. Independent validation needed."
    except RecordingError as error:
        report["development_fit_status"] = str(error)

    axes[1, 0].set(title="Horizontal deviation from GPS", xlabel="Seconds since each leg started", ylabel="Distance (m)")
    axes[1, 1].set(title="Relative height after first usable vertical fix", xlabel="Seconds since each leg started", ylabel="Height change (m)")
    for ax in axes.flat:
        ax.grid(alpha=.25)
    for ax in axes[1]:
        ax.legend(fontsize=8)
    fig.suptitle("ParkBack 0.6.1 · GPS reference vs recorded IMU")
    fig.savefig(output / "diagnosis.png", dpi=160)
    plt.close(fig)
    (output / "report.json").write_text(json.dumps(report, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    print(json.dumps({k: v for k, v in report.items() if k != "legs"}, indent=2))
    for name, record in report["legs"].items():
        print(name, json.dumps({k: v for k, v in record.items() if k not in {"sensor_checks", "recorded_step_length"}},
                               ensure_ascii=False))


if __name__ == "__main__":
    main()
