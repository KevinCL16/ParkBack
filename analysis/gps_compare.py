"""Diagnose one development recording by overlaying IMU and synchronized GPS fixes."""

import argparse
import json
from pathlib import Path
import sys

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np

if __package__:
    from .pdr import RecordingError, load_recording, reconstruct
else:
    from pdr import RecordingError, load_recording, reconstruct


def local_gps(fixes):
    """WGS84 local tangent approximation for a short pedestrian trial."""
    lat, lon = np.deg2rad(fixes[["latitude_deg", "longitude_deg"]].to_numpy()).T
    ref_lat, ref_lon = lat[0], lon[0]
    eccentricity_sq = 0.00669437999014
    denom = np.sqrt(1 - eccentricity_sq * np.sin(ref_lat)**2)
    prime_vertical = 6378137.0 / denom
    meridian = 6378137.0 * (1 - eccentricity_sq) / denom**3
    east = ((lon - ref_lon + np.pi) % (2 * np.pi) - np.pi) * prime_vertical * np.cos(ref_lat)
    north = (lat - ref_lat) * meridian
    return east + 1j * north


def fit_to_gps(imu, gps, accuracy, allow_scale=True):
    """Weighted 2D rotation/translation fit with optional common step scale."""
    weight = 1 / np.maximum(accuracy, 1.0)**2
    imu_center = np.average(imu, weights=weight)
    gps_center = np.average(gps, weights=weight)
    centered = imu - imu_center
    spread = np.sum(weight * abs(centered)**2)
    rotation_scale = np.sum(weight * centered.conj() * (gps - gps_center)) / spread
    if not allow_scale:
        rotation_scale /= abs(rotation_scale)
    return rotation_scale, gps_center - rotation_scale * imu_center


def local_correction(times, anchors, residual, accuracy, support_s=12):
    """A continuous local adjustment that fades to zero beyond GPS support."""
    result = np.zeros(len(times), dtype=complex)
    starts = np.searchsorted(anchors, times - support_s)
    ends = np.searchsorted(anchors, times + support_s, side="right")
    for i, (time, start, end) in enumerate(zip(times, starts, ends)):
        weight = np.maximum(0, 1 - np.abs(anchors[start:end] - time) / support_s)
        weight *= (4 / np.maximum(accuracy[start:end], 1.0))**2
        result[i] = np.sum(weight * residual[start:end]) / (1 + weight.sum())
    return result


def accepted_gps_fixes(recording, max_accuracy_m=8):
    if recording.gps is None or recording.gps.empty:
        raise RecordingError("No GPS fixes. Enable GPS test recording and wait for fixes outdoors.")
    if not np.isfinite(max_accuracy_m) or max_accuracy_m <= 0:
        raise RecordingError("The horizontal accuracy limit must be positive and finite")
    fixes = recording.gps.copy()
    fixes["role"] = "accuracy_rejected"
    fixes.loc[fixes.is_mock, "role"] = "mock_rejected"
    eligible = np.flatnonzero((~fixes.is_mock & (fixes.horizontal_accuracy_m <= max_accuracy_m)).to_numpy())
    if len(eligible) < 6:
        raise RecordingError(f"Only {len(eligible)} GPS fixes meet the accuracy limit; at least 6 are needed.")
    start = recording.metadata["start_elapsed_realtime_ns"]
    times = (fixes.timestamp_ns.to_numpy(dtype=np.int64) - start) / 1e9
    gps = local_gps(fixes.iloc[eligible])
    if np.max(np.abs(gps)) > 5000:
        raise RecordingError("GPS fixes span more than 5 km or contain an extreme jump. Use a short walking trial.")
    accuracy = fixes.horizontal_accuracy_m.to_numpy()
    kept = [0]
    for i in range(1, len(eligible)):
        previous = kept[-1]
        a, b = eligible[[previous, i]]
        dt = times[b] - times[a]
        if dt <= 15 and abs(gps[i] - gps[previous]) > 4 * dt + accuracy[a] + accuracy[b]:
            fixes.loc[b, "role"] = "jump_rejected"
        else:
            kept.append(i)
    indices = eligible[kept]
    gps = gps[kept]
    if len(indices) < 6:
        raise RecordingError("Fewer than 6 GPS fixes remain after jump rejection.")
    return fixes, indices, times[indices], gps, accuracy[indices]


def compare(recording, max_accuracy_m=8):
    fixes, indices, fix_times, gps, gps_accuracy = accepted_gps_fixes(recording, max_accuracy_m)
    live_source = recording.metadata.get("live_preview", {}).get("step_source")
    source = "accelerometer" if str(live_source).startswith("accelerometer") else "auto"
    raw, pdr_summary = reconstruct(recording, step_source=source, length_mode="recorded")
    imu = raw.east_m.to_numpy() + 1j * raw.north_m.to_numpy()
    imu_times = raw.elapsed_s.to_numpy()
    imu_fixes = np.interp(fix_times, imu_times, imu)
    holdout = np.arange(len(indices)) % 3 == 2
    train = ~holdout
    fit_times, fit_gps, fit_imu, fit_accuracy = (v[train] for v in (fix_times, gps, imu_fixes, gps_accuracy))
    if np.max(abs(fit_gps - fit_gps[0])) < 20 or np.max(abs(fit_imu - fit_imu[0])) < 10:
        raise RecordingError("GPS/IMU overlap lacks walking distance for a stable alignment. Record a longer outdoor segment.")

    similarity, offset = fit_to_gps(fit_imu, fit_gps, fit_accuracy)
    if not 0.5 <= abs(similarity) <= 2.0:
        raise RecordingError("The fitted step scale is implausible (outside 0.5–2.0); inspect GPS quality and phone pose.")
    rigid, rigid_offset = fit_to_gps(fit_imu, fit_gps, fit_accuracy, allow_scale=False)
    residual = fit_gps - (similarity * fit_imu + offset)

    def correction(t):
        return local_correction(t, fit_times, residual, fit_accuracy)

    # Retain the baseline's original magnetic ENU in the same CSV.
    aligned = similarity * imu + offset
    corrected = aligned + correction(imu_times)
    raw["fit_east_m"], raw["fit_north_m"] = aligned.real, aligned.imag
    raw["corrected_east_m"], raw["corrected_north_m"] = corrected.real, corrected.imag
    held_time, held_gps, held_imu = (v[holdout] for v in (fix_times, gps, imu_fixes))

    def error(predicted):
        distance = abs(predicted - held_gps)
        return {"rmse_m": float(np.sqrt(np.mean(distance**2))), "median_m": float(np.median(distance))}

    held_aligned = similarity * held_imu + offset
    fixes.loc[indices, "role"] = np.where(holdout, "held_out", "fit")
    fixes.loc[indices, "east_m"] = gps.real
    fixes.loc[indices, "north_m"] = gps.imag
    fixes.loc[indices[holdout], "aligned_error_m"] = abs(held_aligned - held_gps)
    fixes.loc[indices[holdout], "corrected_error_m"] = abs(held_aligned + correction(held_time) - held_gps)
    summary = {
        "session_id": pdr_summary["session_id"], "synthetic": pdr_summary["synthetic"],
        "gps_fixes": {str(k): int(v) for k, v in fixes.role.value_counts().items()},
        "settings": {"max_reported_accuracy_m": max_accuracy_m, "local_support_s": 12, "holdout": "every third accepted fix"},
        "horizontal_fit": {"step_scale": float(abs(similarity)), "rotation_ccw_deg": float(np.degrees(np.angle(similarity)))},
        "held_out_gps_agreement": {
            "imu_rigid_alignment": error(rigid * held_imu + rigid_offset),
            "imu_similarity_fit": error(held_aligned),
            "gps_corrected": error(held_aligned + correction(held_time)),
        },
        "interpretation": "The comparison measures agreement with held-out phone GPS, not surveyed accuracy. "
                          "Local correction fades to zero away from GPS anchors. The global horizontal alignment still applies.",
    }
    return raw, fixes, summary


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("recording", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--max-accuracy", type=float, default=8, help="Maximum reported horizontal accuracy radius (metres)")
    args = parser.parse_args(argv)
    try:
        trajectory, fixes, summary = compare(load_recording(args.recording), args.max_accuracy)
        args.output.mkdir(parents=True, exist_ok=True)
        trajectory.to_csv(args.output / "trajectory.csv", index=False)
        fixes.to_csv(args.output / "gps_fixes.csv", index=False)
        (args.output / "summary.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
        fig, ax = plt.subplots(figsize=(7, 7), layout="constrained")
        ax.plot(trajectory.fit_east_m, trajectory.fit_north_m, label="IMU after global alignment")
        ax.plot(trajectory.corrected_east_m, trajectory.corrected_north_m, label="IMU with local GPS correction")
        for role, marker in (("fit", "."), ("held_out", "x")):
            samples = fixes[fixes.role == role]
            ax.scatter(samples.east_m, samples.north_m, marker=marker, label="GPS " + role.replace("_", " "))
        ax.set(title="GPS test · " + ("synthetic" if summary["synthetic"] else "phone recording"),
               xlabel="GPS local east (m)", ylabel="GPS local north (m)", aspect="equal")
        ax.legend()
        ax.grid(alpha=.25)
        fig.savefig(args.output / "paths.png", dpi=160)
        plt.close(fig)
    except (OSError, ValueError) as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 2
    print(json.dumps(summary, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
