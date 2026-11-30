"""CLI: python analysis/reconstruct.py recording.zip --step-length 0.7 --output results/"""
import argparse
import json
from pathlib import Path
import sys

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

if __package__:
    from .pdr import RecordingError, load_recording, reconstruct
else:
    from pdr import RecordingError, load_recording, reconstruct


def main(argv=None):
    parser = argparse.ArgumentParser(description="ParkBack fixed-phone-pose 2D PDR baseline")
    parser.add_argument("recording", type=Path)
    parser.add_argument("--step-length", type=float, default=0.7, help="Fixed metres per step (default 0.7)")
    parser.add_argument("--length-mode", choices=["fixed", "auto", "recorded"], default="fixed",
                        help="Fixed baseline, uncalibrated amplitude heuristic, or saved phone settings")
    parser.add_argument("--step-coefficient", type=float, help="Optional amplitude coefficient; do not fit on an evaluation route")
    parser.add_argument("--output", type=Path, default=Path("results"))
    parser.add_argument("--step-source", choices=["auto", "detector", "accelerometer"], default="auto")
    parser.add_argument("--max-heading-gap", type=float, default=0.5, help="Maximum orientation interpolation/edge gap, seconds")
    parser.add_argument("--accel-prominence", type=float, default=0.8, help="Fallback peak prominence, m/s^2")
    args = parser.parse_args(argv)
    try:
        recording = load_recording(args.recording)
        trajectory, summary = reconstruct(recording, args.step_length, args.step_source,
                                          args.max_heading_gap, args.accel_prominence,
                                          args.length_mode, args.step_coefficient)
        summary["input"] = str(args.recording.resolve())
        outbound_id = recording.metadata.get("return_reference_session_id")
        if outbound_id:
            summary["return_reference_session_id"] = outbound_id
        args.output.mkdir(parents=True, exist_ok=True)
        trajectory.to_csv(args.output / "trajectory.csv", index=False, float_format="%.8f")
        fig, ax = plt.subplots(figsize=(7, 7))
        ax.plot(trajectory.east_m, trajectory.north_m, "o-", markersize=3, label="Estimated steps")
        ax.scatter([0], [0], color="green", marker="s", s=70, label="Exit / start" if outbound_id else "Car / start")
        ax.scatter([trajectory.east_m.iloc[-1]], [trajectory.north_m.iloc[-1]], color="red", marker="x", s=90, label="Estimated end")
        if summary["synthetic"]:
            title = "SYNTHETIC correctness fixture — NOT FIELD DATA"
        else:
            title = "ParkBack return PDR estimate" if outbound_id else "ParkBack baseline PDR estimate"
        frame = "calibrated frame" if summary["heading_offset_deg"] else "magnetic frame"
        ax.set(title=title, xlabel=f"East (m, {frame})", ylabel=f"North (m, {frame})")
        ax.set_aspect("equal", adjustable="datalim")
        ax.grid(True, alpha=0.3)
        ax.legend()
        fig.tight_layout()
        fig.savefig(args.output / "trajectory.png", dpi=160)
        plt.close(fig)
        (args.output / "summary.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
        print(f"{summary['step_count']} steps via {summary['step_source']}; distance {summary['distance_m']:.2f} m; "
              f"endpoint ({summary['endpoint_east_m']:.2f} E, {summary['endpoint_north_m']:.2f} N) m")
        for warning in summary["warnings"]:
            print(f"WARNING: {warning}")
        print(f"Saved trajectory.csv, trajectory.png, summary.json in {args.output.resolve()}")
        return 0
    except (RecordingError, OSError, ValueError) as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
