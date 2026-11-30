# 3D visual return accuracy changes

The visual comparison holds fixed the raw step counts, step lengths, and
recorded barometric heights. The phone first displays the saved route and the
live estimate in the same exit-relative frame. Successive 5 m chords in the
two traces must be nearly straight to contribute a heading difference. At
least three consistent chords within the last five can adjust the direction
of later steps. The correction is limited to 12°, with at most 4° change at
each boundary. The raw ZIP remains usable without these adjustments.

## What caused the error in the field archive

Horizontally anchored GPS comparisons are diagnostic. With hindsight, the
older GPS outbound `fab6dbb0` benefits most from a direction correction. A
fixed heading change alone moves its path RMSE from 59.56 m to 19.26 m. The
linked return `8d9d551c` instead benefits most from a scale change, from
26.76 m to 14.76 m. The best retrospective joint corrections differ sharply
across routes. In particular, fitting common correction values from other
route groups moves O2 from 4.60 m to 13.74 m. Short heading averages produce
only small gains, such as 4.60 m to 4.56 m for the centered average on O2.
[All six GPS comparisons](report.json)

## Bounded return adjustment in the Android implementation

The paired results below use the 0.6.11 APK's Kotlin implementation, replaying
the existing IMU and pressure samples through its live tracker in chronological
order. G-return uses the method for its displayed position. Existing linked
G-return recordings can be viewed with the same 3D correction after upgrading.

| Paired archive | Actual live-replay IMU endpoint gap to the saved car node |
|---|---:|
| Recent GPS-off garage pair | 6.02 → 4.86 m |
| Earlier GPS-off return pair | 6.58 → 3.62 m |
| Older GPS development pair, GPS excluded during inference | 88.32 → 87.10 m |

These are relative disagreements between recorded trajectories. The revised
APK has not yet been field-tested on a phone or evaluated with surveyed garage
coordinates. The large-error development pair remains severe. In the recorded
route comparison for the recent garage, route agreement RMSE moves from 4.09 m
to 3.77 m. Earlier saved replay does not find enough consistent chords and keeps
its original track. The live and saved trackers can have different startup
steps on older exports. [APK live and saved outputs](apk_visual_replay.tsv)

## Reproduce

Run `python -m analysis.evaluate_step_heading <12 original ZIPs> --output results/step-heading/report.json`.
Run `python -m analysis.evaluate_local_return --output results/step-heading/local_return.json`
for the recorded-route model. Run `ReplayVisual.java` with the 0.6.11 APK app
classes translated using the [historical APK procedure](../apk-baseline-064/README.md),
and supply the matched outbound and return ZIPs in that order. GPS comparisons
use GPS only as development reference. [Garage overlay](garage-visual.png)
