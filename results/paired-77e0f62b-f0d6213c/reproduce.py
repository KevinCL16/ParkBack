"""Reproduce the single linked-pair diagnosis from the two original ZIPs."""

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
from analysis.check_recording import inspect
from analysis.height import relative_height
from analysis.pdr import load_recording, reconstruct


def build_leg(path, recording, output, label):
    checks = inspect(recording)
    height, checks["relative_height"] = relative_height(recording)
    height.to_csv(output / f"{label}_height.csv", index=False)
    modes = {}
    for name, mode, step_length in (
        ("recorded_auto", "recorded", 0.7),
        ("fixed_070", "fixed", 0.7),
        ("fixed_at_auto_mean", "fixed", None),
    ):
        if step_length is None:
            step_length = modes["recorded_auto"][1]["step_length_m"]
        frame, summary = reconstruct(recording, step_length=step_length,
                                     step_source="detector", length_mode=mode)
        frame.to_csv(output / f"{label}_{name}.csv", index=False)
        modes[name] = frame, summary
    auto = modes["recorded_auto"][0]
    lengths = auto.step_length_m.dropna()
    meta = recording.metadata
    report = {
        "session_id": meta["session_id"],
        "input_sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
        "duration_s": meta["duration_ns"] / 1e9,
        "app_version": meta["app_version"],
        "recorded_step_settings": meta["step_length"],
        "recorded_live_diagnostics": meta["live_diagnostics"],
        "mode_results": {name: summary for name, (_, summary) in modes.items()},
        "auto_lengths_quantiles_m": {str(q): float(lengths.quantile(q)) for q in [0, 0.1, 0.5, 0.9, 1]},
        "checks": checks,
    }
    return modes, height, report


def at_fraction(points, fractions):
    distance = np.r_[0, np.cumsum(np.linalg.norm(np.diff(points, axis=0), axis=1))]
    progress = distance / distance[-1]
    return np.column_stack([np.interp(fractions, progress, coordinate) for coordinate in points.T])


def magnetic_bearing(displacement):
    return float(np.degrees(np.arctan2(*displacement)) % 360)


def paired_comparison(outbound, returning):
    # Reverse the outbound path and subtract its exit. Return already begins at its own origin.
    out_xy = outbound[["east_m", "north_m"]].to_numpy()[::-1].copy()
    out_xy -= out_xy[0].copy()
    ret_xy = returning[["east_m", "north_m"]].to_numpy()
    delta = ret_xy[-1] - out_xy[-1]
    angle_out = magnetic_bearing(out_xy[-1])
    angle_ret = magnetic_bearing(ret_xy[-1])
    fraction = np.linspace(0, 1, 101)
    residual = np.linalg.norm(at_fraction(out_xy, fraction) - at_fraction(ret_xy, fraction), axis=1)
    report = {
        "outbound_reversed_endpoint_enu_m": out_xy[-1].tolist(),
        "return_endpoint_enu_m": ret_xy[-1].tolist(),
        "endpoint_delta_enu_m": delta.tolist(),
        "horizontal_closure_m": float(np.linalg.norm(delta)),
        "endpoint_bearing_difference_deg": float((angle_ret - angle_out + 180) % 360 - 180),
        "normalized_distance_xy_separation_rms_m": float(np.sqrt(np.mean(residual**2))),
        "separation_at_progress_m": {str(i): float(residual[i]) for i in [0, 25, 50, 75, 100]},
    }
    if min(len(out_xy), len(ret_xy)) > 10:
        out_bearing = magnetic_bearing(out_xy[10])
        ret_bearing = magnetic_bearing(ret_xy[10])
        report["first_ten_estimated_steps_from_exit"] = {
            "outbound_reversed_displacement_enu_m": out_xy[10].tolist(),
            "return_displacement_enu_m": ret_xy[10].tolist(),
            "outbound_reversed_bearing_deg": out_bearing,
            "return_bearing_deg": ret_bearing,
            "bearing_difference_deg": (ret_bearing - out_bearing + 180) % 360 - 180,
            "horizontal_separation_m": float(np.linalg.norm(ret_xy[10] - out_xy[10])),
            "interpretation": "Same detected-step index is an early-segment diagnostic, not independently matched physical locations.",
        }
    return out_xy, ret_xy, residual, report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("outbound", type=Path)
    parser.add_argument("returning", type=Path)
    args = parser.parse_args()
    output = Path(__file__).resolve().parent
    outbound, returning = load_recording(args.outbound), load_recording(args.returning)
    out_meta, ret_meta = outbound.metadata, returning.metadata
    assert ret_meta["return_reference_session_id"] == out_meta["session_id"]
    assert out_meta.get("return_reference_session_id") is None
    for meta in (out_meta, ret_meta):
        assert meta["step_length"]["algorithm"] == "amplitude_v1"
        assert meta["live_preview"]["step_source"] == "step_detector"
    out_modes, out_h, out_report = build_leg(args.outbound, outbound, output, "outbound")
    ret_modes, ret_h, ret_report = build_leg(args.returning, returning, output, "return")
    dz = float(ret_h.relative_height_m.iloc[-1] + out_h.relative_height_m.iloc[-1])
    report = {
        "linked_pair": True,
        "gap_between_legs_s": (ret_meta["start_elapsed_realtime_ns"] - out_meta["end_elapsed_realtime_ns"]) / 1e9,
        "outbound": out_report, "return": ret_report,
        "height_closure_m": dz,
        "spatial_alignment": "Reverse outbound and translate its endpoint to the exit origin. No fitted rotation, translation, or scaling.",
        "ground_truth": "Pair identity and user-reported same route. No independent measured positions, height, distance, or step count.",
        "modes": {},
    }
    figure, axes = plt.subplots(2, 2, figsize=(11, 9), layout="constrained")
    axes[0, 1].sharex(axes[0, 0])
    axes[0, 1].sharey(axes[0, 0])
    residual_ax, height_ax = axes[1]
    styles = [("recorded_auto", "Recorded auto", "#29747a"),
              ("fixed_070", "Fixed 0.70 m", "#555555"),
              ("fixed_at_auto_mean", "Fixed at each leg's auto mean", "#865eb7")]
    for index, (name, label, color) in enumerate(styles):
        out_frame, ret_frame = out_modes[name][0], ret_modes[name][0]
        np.testing.assert_array_equal(out_frame.timestamp_ns, out_modes["recorded_auto"][0].timestamp_ns)
        np.testing.assert_array_equal(ret_frame.timestamp_ns, ret_modes["recorded_auto"][0].timestamp_ns)
        np.testing.assert_allclose(out_frame.heading_deg, out_modes["recorded_auto"][0].heading_deg, atol=0, rtol=0)
        np.testing.assert_allclose(ret_frame.heading_deg, ret_modes["recorded_auto"][0].heading_deg, atol=0, rtol=0)
        out_xy, ret_xy, residual, metrics = paired_comparison(out_frame, ret_frame)
        metrics["three_dimensional_closure_m"] = float(np.hypot(metrics["horizontal_closure_m"], dz))
        report["modes"][name] = metrics
        residual_ax.plot(np.arange(101), residual, label=label, color=color)
        if index < 2:
            ax = axes[0, index]
            ax.plot(*out_xy.T, label="Outbound reversed", color="#326699")
            ax.plot(*ret_xy.T, label="Return", color="#c5582f")
            ax.scatter(0, 0, color="#333333", marker="s", s=24)
            ax.scatter(*out_xy[-1], color="#326699", marker="x")
            ax.scatter(*ret_xy[-1], color="#c5582f", marker="x")
            ax.set(title=f"{label} · {metrics['horizontal_closure_m']:.1f} m closure",
                   xlabel="Magnetic east (m)", ylabel="Magnetic north (m)", aspect="equal")
            ax.legend(loc="upper left")
            ax.grid(alpha=0.25)
    residual_ax.set(title="Horizontal separation at estimated progress", xlabel="Fraction of each track’s length (%)",
                    ylabel="Separation (m)")
    residual_ax.legend()
    rev = out_h.iloc[::-1]
    height_ax.plot((rev.elapsed_s.iloc[0] - rev.elapsed_s), rev.relative_height_m - rev.relative_height_m.iloc[0],
                   label="Outbound reversed", color="#326699")
    height_ax.plot(ret_h.elapsed_s, ret_h.relative_height_m, label="Return", color="#c5582f")
    height_ax.set(title=f"Relative barometric height · {dz:+.2f} m endpoint difference",
                  xlabel="Seconds along each recording", ylabel="Height relative to exit (m)")
    height_ax.legend()
    for ax in axes[1]:
        ax.grid(alpha=0.25)
    figure.suptitle("ParkBack 0.5.0 · Linked outbound and return")
    figure.savefig(output / "paired_diagnostics.png", dpi=160)
    plt.close(figure)
    pd.DataFrame({name: metrics["separation_at_progress_m"] for name, metrics in report["modes"].items()}
                 ).to_csv(output / "progress_checkpoints.csv", index_label="percent")
    (output / "paired_report.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"outbound": out_report["session_id"], "return": ret_report["session_id"],
                      "gap_s": report["gap_between_legs_s"], "modes": report["modes"],
                      "height_closure_m": dz}, indent=2))


if __name__ == "__main__":
    main()
