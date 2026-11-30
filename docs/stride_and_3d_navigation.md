# Automatic step length and 3D return navigation (0.5.0)

This is a foreground, map-free prototype using magnetic ENU PDR and relative
barometric height. No GPS, floor height, floor number or trained model is needed.
Here step length means metres per detected footstep, not the two-foot gait cycle
sometimes called a stride.

## Phone workflow

Update the APK without uninstalling or clearing data to preserve private routes.

1. Optional calibration: on a separate measured level path of 3–200 m, record
   at least 10 detected steps using the normal flat, screen-up, top-edge-forward
   grip. Stand three seconds after Start, walk exactly the measured distance,
   Stop/save. Enter that distance and tap **Calibrate auto scale from latest
   walk**. The app counts steps and saves the scale; no manual step count is
   required. Export this calibration ZIP and keep the measured distance.
2. For the actual car-to-exit recording, enable **Estimate step length
   automatically (IMU heuristic)**, or retain the fixed/manual baseline.
   Leave **Find car: reverse saved 3D route** unchecked. At the car, Start,
   stand three seconds, walk to the exit, and Stop/save/export.
3. At that same physical exit, check **Find car: reverse saved 3D route** and
   tap **Start Find Car**. Stand three seconds to zero current relative height.
   Keep the same phone pose/height and retrace the route.
4. Blue is the reversed saved route; orange is the independently estimated
   current return trail; green marks the recorded car location. Read the
   left/right/turn-around/up/down prompt, estimated remaining route distance,
   horizontal deviation and height deviation. The separate height panel remains
   available. Stop stays pinned and saves/exports the return session.

Return setup follows the original outbound UUID even if the latest saved ZIP
is already a return. In 0.5.1, while that return is still the latest recording,
tap **Export linked outbound ZIP** to save its original outbound ZIP from the
same phone. **Export latest recording ZIP** saves the return itself.
Restarting navigation
assumes beginning at the original exit; arbitrary mid-route relocalization is
not implemented. A saved/reopened return shows its original reference and the
existing saved XY/height reconstruction; it does not resume a live location.

## Automatic estimation and calibration contract

amplitude_v1 is inspired by the fourth-root acceleration-amplitude relationship
in [Weinberg, Analog Devices AN-602](https://www.analog.com/media/en/technical-documentation/application-notes/513772624an602.pdf).
ParkBack adapts it to acceleration magnitude and robust percentiles for the
agreed phone pose. It is not that paper's validated hardware/body placement,
and no published accuracy figure is transferred to this app.

For a step at event time t:

- Use acceleration magnitudes in [t-0.8 s,t], never future samples.
- At least eight samples, at least 0.25 s span, latest sample within 0.1 s and
  no internal interval over 0.1 s are required.
- A is the difference between sorted samples at floor(0.95*(n-1)) and
  floor(0.05*(n-1)). If A<0.1 m/s² or timing is unusable, use the manual fallback
  and show a warning.
- Length = K*A^(1/4), clipped to 0.25–1.2 m with a visible warning.
- Default K=0.4 is an **uncalibrated engineering assumption**, not a measured
  personal scale. The live history holds up to 12 s/4096 acceleration samples;
  excessively delayed callbacks can therefore fall back.
- Calibration sets K=measured_distance/sum(A^(1/4)) over detected steps.
  Missing factors, fewer than 10 steps, implausible K or clipping reject calibration.
  Do not use the same calibration walk as independent accuracy evidence.

One coefficient cannot compensate for missed steps, shaking, phone-to-body
coupling, running, stair gait or changes in grip. IMU-only magnitude does not
provide a guaranteed absolute horizontal scale. A separate distance reference
improves scale calibration but does not certify field accuracy.

Preferences retain the coefficient and source session ID. New ZIP metadata
adds step_length with algorithm, coefficient, manual fallback, source session,
window and limits; raw schema version 1, CSV rows and ZIP members stay unchanged.
Each saved route is rebuilt for navigation with its **recorded** scale/source,
so changing today's preview settings cannot silently rescale the blue route.
The current return uses the settings selected before its Start.

Python keeps the default fixed 0.7 m baseline. To use saved length settings:

    python analysis/reconstruct.py recording.zip --length-mode recorded --output results/walk

To explicitly try the uncalibrated heuristic:

    python analysis/reconstruct.py recording.zip --length-mode auto --output results/auto

Automatic output includes per-step step_length_m. The existing step-source
option remains separate; use --step-source accelerometer for a recorded detector
override. Causal live acceleration steps and zero-phase saved steps can differ.

## 3D route and guidance contract

ReturnRoute3D merges saved PDR step positions with timestamped pressure height.
Height-only events hold the last XY position, so a no-step elevator interval
cannot manufacture horizontal motion. Reverse the nodes in the same magnetic
ENU frame and subtract outbound endpoint E, N and height. Exit is (0,0,0).
The current return starts its own XY origin and three-second height baseline.
No floor model is used.

The 3D route uses continuous, calibrated outbound pressure with a fresh endpoint
(within two seconds). Missing, gapped or stale outbound pressure yields an
explicit **2D only** reference. A pressure-only elevator route is supported
without walking steps. Unusable heading for a walking route prevents setup.

ReturnNavigator projects current estimates onto nearby ordered segments only,
using XYZ distance where height exists. It searches at most six metres ahead
and caps each progress increment using observed movement (at most three metres
per update). Progress never jumps globally to a nearby loop arm or another
level. The orange position/trail is never snapped or corrected.

A two-metre lookahead supplies bearing relative to current phone-top heading
and vertical change. Cross-track over four metres or height deviation over
two metres displays route disagreement. Stale/invalid heading, skipped PDR
steps, or missing/stale/gapped return height pauses 3D guidance. These are
prototype thresholds, not empirically validated detection guarantees.

The near-car message requires a 3D reference, at least 95% ordered progress,
no more than 1.5 m remaining and current XYZ within 1.5 m of the saved car.
It always requests visual confirmation. A 2D-only reference cannot trigger
that 3D near-car condition. Small residuals cannot prove actual arrival.

The view is a 3D projection, not a garage map or a surveyed reconstruction.
PDR applies the estimated per-step distance in the horizontal plane; on stairs
and ramps this still over/underestimates planar distance. Pressure drift, magnetic
changes between visits, missed steps, hand motion and overlapping routes can
break guidance. There is no map matching, obstacle awareness, arbitrary
relocalization, background navigation or guaranteed arrival.

## Verification boundary

New deterministic tests exercise amplitude response, clipping/fallback,
calibration, large timestamps, live/saved agreement, metadata retention, reversed
3D origins, L-turns, zero-step elevator movement, mixed walking/elevator holds,
overlapping levels, loops, stale data, off-route positions and near-car guards.
The shared SYNTHETIC Android-schema ZIP also executes reader -> automatic PDR ->
3D reverse route -> navigation. Synthetic modifications remain labeled synthetic.

No new field collection, personal-scale accuracy experiment, paired return
trial, trained ML model or physical phone UI test was performed. Existing real
data is used only by the unchanged timestamp-compatibility test. See
[validation](validation.md) for exact counts, logs and the phone acceptance gate.
