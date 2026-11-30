"""Compare magnetic and relative Android heading on the same monotonic clock."""

import argparse
import csv
import json
from pathlib import Path

import numpy as np

from .pdr import GAME_VECTOR, RecordingError, load_recording, rotation_headings, synchronize_headings


GRID_NS = 100_000_000
MAX_GAP_S = 0.25
CSV_FIELDS = ("timestamp_ns", "elapsed_s", "rotation_vector_relative_deg",
              "game_rotation_vector_relative_deg", "game_minus_rotation_deg")


def bracketed(grid, times):
    upper = np.searchsorted(times, grid, side="left").clip(0, len(times) - 1)
    lower = (upper - 1).clip(0, len(times) - 1)
    return (grid >= times[0]) & (grid <= times[-1]) & (
        (times[upper] == grid) | (times[upper] - times[lower] <= MAX_GAP_S * 1e9))


def wrap_deg(angles_rad):
    return (np.rad2deg(angles_rad) + 180) % 360 - 180


def compare(recording):
    game = next((s for s in recording.metadata["sensors"] if s["sensor_type"] == GAME_VECTOR), None)
    summary = dict(session_id=recording.metadata.get("session_id"), synthetic=recording.metadata["synthetic"],
                   game_event_count=0 if game is None else game["event_count"],
                   max_heading_gap_s=MAX_GAP_S, requested_sample_hz=1_000_000_000 / GRID_NS)
    if not summary["game_event_count"]:
        detail = "optional_stream_absent" if game is None else game.get("status", "no_events")
        summary.update(status="no_events" if detail == "registered" else detail, pairs=0)
        return summary, []

    magnetic_ns, magnetic = rotation_headings(recording.events, skip_vertical=True)
    game_ns, relative = rotation_headings(recording.events, sensor_type=GAME_VECTOR, skip_vertical=True)
    start = recording.metadata["start_elapsed_realtime_ns"]
    end = recording.metadata["end_elapsed_realtime_ns"]
    grid_samples = (end - start) // GRID_NS + 1
    if len(magnetic_ns) and len(game_ns):
        # Empty time bins are skipped without allocating an array for the full session duration.
        grid = start + np.unique((magnetic_ns - start) // GRID_NS) * GRID_NS
        common = grid[bracketed(grid, magnetic_ns) & bracketed(grid, game_ns)]
    else:
        common = np.empty(0, dtype=np.int64)
    if len(common) < 2:
        summary.update(status="insufficient_overlap", pairs=len(common), grid_samples=grid_samples)
        return summary, []

    mag_at_grid = synchronize_headings(common, magnetic_ns, magnetic, max_gap_s=MAX_GAP_S)
    game_at_grid = synchronize_headings(common, game_ns, relative, max_gap_s=MAX_GAP_S)
    mag_change = mag_at_grid - mag_at_grid[0]
    game_change = game_at_grid - game_at_grid[0]
    disagreement = wrap_deg(game_change - mag_change)
    rows = list(zip(common.tolist(), ((common - start) / 1e9).tolist(), wrap_deg(mag_change).tolist(),
                    wrap_deg(game_change).tolist(), disagreement.tolist()))
    summary.update(status="compared", pairs=len(common), grid_samples=grid_samples, anchor_ns=int(common[0]),
                   first_elapsed_s=float((common[0] - start) / 1e9),
                   last_elapsed_s=float((common[-1] - start) / 1e9),
                   median_disagreement_deg=float(np.median(abs(disagreement))),
                   p95_disagreement_deg=float(np.percentile(abs(disagreement), 95)),
                   terminal_game_minus_rotation_deg=float(disagreement[-1]))
    return summary, rows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("recording", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    try:
        summary, rows = compare(load_recording(args.recording))
    except RecordingError as exc:
        parser.error(str(exc))
    args.output.mkdir(parents=True, exist_ok=True)
    (args.output / "summary.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
    if rows:
        with (args.output / "heading_comparison.csv").open("w", newline="", encoding="utf-8") as stream:
            writer = csv.writer(stream)
            writer.writerow(CSV_FIELDS)
            writer.writerows(rows)
    print(f"{summary['status']}: {summary['pairs']} paired headings")


if __name__ == "__main__":
    main()
