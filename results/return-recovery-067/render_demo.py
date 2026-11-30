"""Render the original and updated matchers against the same recorded garage walk."""

import argparse
import json
from pathlib import Path

import matplotlib
matplotlib.use("Agg")
from matplotlib import pyplot as plt
from matplotlib.animation import FFMpegWriter
import numpy as np

from compare import read, summarize


HERE = Path(__file__).resolve().parent
FPS = 20
SPEED = 4
NAVY = "#162738"
MUTED = "#526370"
BLUE = "#294e88"
TEAL = "#006c63"
RUST = "#a84923"
PAPER = "#f3f6f8"


def input_replay():
    trace, old = read(HERE.parent / "garage-385f1fd4" / "replay.tsv")
    new_trace, new = read(HERE / "replay.tsv")
    times = np.asarray([tick["time_s"] for tick in old])
    if trace != new_trace or not np.array_equal(times, [tick["time_s"] for tick in new]):
        raise ValueError("Comparison requires identical recorded trajectory points and navigation timestamps")
    paths = {"out": [], "return": []}
    for row in trace:
        if row.startswith("POINT\t"):
            _, direction, time, east, north = row.split("\t")
            paths[direction].append((int(time) / 1e9, float(east), float(north)))
    outbound = np.asarray(paths["out"])[:, 1:]
    reference = outbound[::-1] - outbound[-1]
    return reference, np.asarray(paths["return"]), times, old, new


def render(output):
    reference, walk, times, old, new = input_replay()
    before, after = summarize(old), summarize(new)
    old_remaining = np.asarray([tick["remaining_m"] for tick in old])
    new_remaining = np.asarray([tick["remaining_m"] for tick in new])
    disagreement = next(tick["time_s"] for tick in old if "Route disagreement" in tick["status"])
    recovery = after["first_recovery"]["time_s"]
    residual_m = float(np.linalg.norm(reference[-1] - walk[-1, 1:]))

    plt.rcParams.update({"font.family": "DejaVu Sans", "text.color": NAVY, "axes.labelcolor": NAVY,
                         "xtick.color": MUTED, "ytick.color": MUTED, "axes.edgecolor": "#bac6cf",
                         "axes.titleweight": "bold", "axes.titlesize": 15, "axes.labelsize": 12,
                         "xtick.labelsize": 10, "ytick.labelsize": 10})
    figure = plt.figure(figsize=(12.8, 7.2), facecolor=PAPER)
    figure.text(.055, .91, "ParkBack · Garage return replay", size=29, weight="bold")
    figure.text(.056, .864, "Recorded phone IMU  ·  GPS off  ·  Kotlin navigation replay  ·  4× playback",
                size=12, color=MUTED)

    path_ax = figure.add_axes([.078, .244, .378, .525])
    progress = figure.add_axes([.55, .287, .392, .478])
    for axes in (path_ax, progress):
        axes.set_axisbelow(True)
        axes.grid(True, color="#e5ebf0", linewidth=.7)
        axes.spines[["top", "right"]].set_visible(False)

    path_ax.set_title("Recorded return trajectory", loc="left", pad=15)
    path_ax.plot(*reference.T, color=BLUE, linewidth=2.8, label="Stored route, reversed")
    track, = path_ax.plot([], [], color=TEAL, linewidth=2.8, label="Return IMU estimate")
    point, = path_ax.plot([], [], "o", color=TEAL, markeredgecolor="white", markersize=8)
    path_ax.scatter(*reference[0], s=35, color=NAVY, zorder=3)
    path_ax.scatter(*reference[-1], s=70, marker="x", color=BLUE, linewidths=2.1, zorder=3)
    path_ax.annotate("Exit", reference[0], xytext=(8, 5), textcoords="offset points", fontsize=10)
    path_ax.annotate("Stored car", reference[-1], xytext=(8, -18), textcoords="offset points", fontsize=10)
    combined = np.vstack([reference, walk[:, 1:]])
    path_ax.set(xlim=(combined[:, 0].min() - 6, combined[:, 0].max() + 10),
                ylim=(combined[:, 1].min() - 5, combined[:, 1].max() + 7),
                xlabel="Local east (m)", ylabel="Local north (m)")
    path_ax.set_aspect("equal", adjustable="box")
    path_ax.legend(loc="lower left", fontsize=9, framealpha=.98)

    progress.set_title("Remaining route estimate", loc="left", pad=15)
    progress.set(xlim=(0, 100), ylim=(0, 125), xlabel="Recorded time (s)", ylabel="Route remaining (m)")
    progress.axvspan(disagreement, recovery, color="#e8edf1", zorder=0)
    updated, = progress.step([], [], where="post", color=TEAL, linewidth=2.8, label="Updated matcher")
    previous, = progress.step([], [], where="post", color=RUST, linewidth=2.0, linestyle="--",
                              label="Original matcher", zorder=4)
    cursor = progress.axvline(0, color="#93a4af", linewidth=.8, zorder=2)
    progress.legend(loc="upper right", fontsize=9, framealpha=.98)

    figure.text(.55, .19, "Original matcher", size=10, color=RUST)
    figure.text(.76, .19, "Updated matcher", size=10, color=TEAL)
    old_text = figure.text(.548, .142, "", size=21, weight="bold", color=RUST)
    new_text = figure.text(.758, .142, "", size=21, weight="bold", color=TEAL)
    clock = figure.text(.936, .865, "", size=12, color=MUTED, ha="right")
    caption = figure.text(.056, .087, "", size=13, weight="bold")
    note = figure.text(.056, .052, "", size=10, color=MUTED)

    writer = FFMpegWriter(fps=FPS, codec="libx264", extra_args=["-pix_fmt", "yuv420p", "-movflags", "+faststart"],
                          metadata={"title": "ParkBack GPS-off garage return replay"})
    stage = output.with_suffix(".rendering.mp4")
    frame_count = int(np.ceil(times[-1] * FPS / SPEED)) + 1 + 6 * FPS
    try:
        with writer.saving(figure, str(stage), dpi=100):
            for index in range(frame_count):
                t = min(index * SPEED / FPS, times[-1])
                k = int(np.searchsorted(times, t + 1e-9, side="right"))
                step = int(np.searchsorted(walk[:, 0], t + 1e-9, side="right"))
                track.set_data(walk[:step, 1], walk[:step, 2])
                point.set_data(walk[step - 1:step, 1], walk[step - 1:step, 2])
                # Extend the most recent value through the display cursor without inventing navigation updates.
                history = np.r_[times[:k], t]
                previous.set_data(history, np.r_[old_remaining[:k], old_remaining[k - 1]])
                updated.set_data(history, np.r_[new_remaining[:k], new_remaining[k - 1]])
                cursor.set_xdata([t, t])
                old_text.set_text(f"{old_remaining[k - 1]:.2f} m")
                new_text.set_text(f"{new_remaining[k - 1]:.2f} m")
                clock.set_text(f"{t:.1f} / {times[-1]:.1f} s")
                if t >= times[-1]:
                    caption.set_text(f"The raw IMU endpoint remains {residual_m:.2f} m from the stored car point.")
                    note.set_text(f"Replayed arrival prompts: {before['near_car_ticks']} original, {after['near_car_ticks']} updated.")
                elif t >= recovery:
                    caption.set_text("The updated matcher resumes progress along the saved route.")
                    note.set_text("Both matchers use identical IMU positions; only the displayed route progress changes.")
                elif t >= disagreement:
                    caption.set_text("The original matcher stops updating after a route disagreement.")
                    note.set_text("The raw return path continues to accumulate new steps.")
                else:
                    caption.set_text("Both matchers follow the same recorded return from the exit.")
                    note.set_text("Route remaining is a navigation estimate. Coordinates are local to the recorded route.")
                writer.grab_frame()
    finally:
        plt.close(figure)
    stage.replace(output)
    print(json.dumps(dict(duration_s=frame_count / FPS, frames=frame_count, ticks=len(times),
                          original_remaining_m=before["final"]["remaining_m"],
                          updated_remaining_m=after["final"]["remaining_m"], endpoint_m=residual_m)))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=Path("output/ParkBack_Garage_Replay.mp4"))
    args = parser.parse_args()
    args.output.parent.mkdir(parents=True, exist_ok=True)
    render(args.output)


if __name__ == "__main__":
    main()
