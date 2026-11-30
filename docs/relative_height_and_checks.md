# Relative height, return comparison and automated checks (0.4.0)

Version 0.5.0 extends this with automatic step length and 3D return prompts;
see [the current workflow](stride_and_3d_navigation.md).
The earlier return checkbox is now labeled **Find car: reverse saved 3D route**.

No floor height, floor number, building map, GPS or trained model is required.
Continuous relative barometric height is compared with an outbound recording
in reverse order. This is a monitoring aid, without an automatic arrival claim.

## Phone workflow

1. Update without uninstalling or clearing app data to retain private recordings.
   Leave **Compare return height with saved outbound route** unchecked for the
   outbound walk. Start at the car, stand still at least three seconds, walk
   to the exit and Stop.
2. For return comparison, physically begin at that saved route's **endpoint**.
   Check the return option, Start and stand still three seconds again.
   Hold the phone at a consistent height. No floor or sea-level value is entered.
3. Blue is the reversed outbound height, re-zeroed at its end. Orange is the
   current recording, whose start is zero. Return mode scrolls to the height plot.
4. Stop saves raw data. A return ZIP links the original outbound session ID.
   Relaunch/another return follows that original link instead of reversing the
   previous return. Keep both private ZIPs; export both for backup.

Only canonical UUID sibling ZIPs in app-private storage may be linked. Missing,
corrupt or stale-endpoint references explicitly prevent comparison setup.
Ordinary recording remains available. Leaving the app during reference loading
cancels setup rather than starting a background session.

## Continuous relative height

RelativeHeightTracker and analysis/height.py implement baro_delta_v1:

- Collect a continuous three-second pressure window (at least three samples);
  its median is the reference. A gap over two seconds restarts calibration.
- Accept finite pressure in (0,2000] hPa. Height diagnostics never modify raw CSV.
- Apply a causal pressure low-pass with tau=1 s using actual integer-ns intervals.
  A gap over two seconds resets filtering and visibly breaks the height line.
- Use H(p)=44330*(1-(p/1013.25)^(1/5.255)); relative height is
  H(filtered pressure)-H(reference pressure), in metres.
- Height does not require steps or valid phone heading. Elevator-like motion
  remains visible with zero steps; available height survives a failed horizontal
  reconstruction. Missing/stale pressure is explicitly reported.
- Phone height preview caps at 20,000 points; raw logging continues. Outbound
  endpoint pressure older than two seconds is rejected as a return anchor.

This uses the [Android altitude relation](https://developer.android.com/reference/android/hardware/SensorManager#getAltitude(float,%20float))
as a difference, without claiming absolute altitude.

The reverse reference is h_out(reverse progress)-h_out(end). Current return height
is independently zeroed at its start. Neither curve needs a floor model.
Re-zeroing does not remove pressure drift during either walk. Airflow, changing
pressure and phone height can still affect the signal; no drift correction is
claimed.

## Height is not a unique position

Where steps exist, the reference is reversed by detected-step progress, so
different walking speed does not force equal timestamps. Extra/missed steps
can misalign this progress. Multiple heights at one step (including elevator
movement) produce an expected height **range**, not a unique matched position.
With no reference steps, reversed elapsed-time curves are shown with a pacing
warning. There is no floor assignment, route snapping or automatic arrival test.
The planar fixed-stride distance remains approximate on stairs and ramps.

## Automated checks

On the phone, hardware mode also runs the causal acceleration diagnostic and
displays both cumulative counts. Startup/gap limitations remain visible.
Agreement does not establish the true count.

From the repository root, one command produces a fuller check:

    python analysis/check_recording.py recording.zip --output results/check

Outputs: check_report.json, height_profile.csv, reverse_height_reference.csv,
and height_profile.png when a baseline exists. The report retains:

- Strict schema/timestamp/count validation and stream counts/gaps.
- Hardware events versus the existing offline zero-phase acceleration detector
  (prominence 0.8 m/s²), with raw counts and count differences.
- RV net heading change versus gyro-predicted change over synchronized continuous
  overlap (interpolation gaps <=0.1 s). Rotate gyro into ENU and integrate the
  derivative of physical top-edge heading. RV fusion itself uses IMU signals,
  so this is not independent angular ground truth.
- Relative-height settings, baseline, gaps and endpoint estimate.
- ground_truth_accuracy=NOT MEASURED, always. No guessed accuracy percentage,
  parameter fitting, learned classifier or automatic physical verification.

## One supplied residential-road record

The single user ZIP was checked with frozen defaults, without changing raw bytes
or running a new collection, parameter sweep or training job.

| Regime / observation | Result |
|---|---:|
| Hardware Step Detector events | 107 |
| Offline zero-phase acceleration peaks | 115 |
| Native causal acceleration diagnostic in timestamp replay | 116 |
| RV net heading change over 66.870 s overlap | -102.646 degrees |
| Gyro-predicted net change over the same overlap | -88.912 degrees |
| Net RV-minus-gyro difference | -13.734 degrees |
| RMS of 1-second consistency residuals | 0.965 degrees |
| Pressure samples / height output points | 430 / 411 |
| Final relative barometric height | -0.475 m |

Disagreement does not identify which method is correct. A 7.48% count difference
relative to hardware is not a 7.48% true counting error. The net turn difference
is not a measured compass error. The height value does not prove actual descent
or a floor change. No independent true steps, trajectory or height was supplied.

Artifacts: results/first-field/automatic-check/. Tests and logs are recorded in
docs/validation.md. Real recordings remain local and are not packaged in the APK.
