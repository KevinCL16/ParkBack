# ParkBack

**Android 1.0.0 · owner edition.** Tap **记录停车路线** beside the car, then **到出口了，保存路线** at the exit. Return to the same exit and tap **找车**. **路线历史** lets you replay, export, or choose a previous outbound route. Hold the phone flat with its top edge forward and keep the app in the foreground. Garage use requires no GPS.

[Install the APK](output/ParkBack-Final/ParkBack-1.0.0.apk) · [Engineering record](docs/ParkBack_Technical_Record.md) · [Final report](output/ParkBack-Final/ParkBack_Final_Report.pdf) · [Editable presentation](output/ParkBack-Final/ParkBack_Final_Presentation.pptx)

### Research prototype and development tools

CS 6301 Mobile Computing, UT Dallas: a map-free parking prototype.
Record a walk from your parked car with an Android phone and see **live steps,
heading and a pedestrian dead reckoning (PDR) trajectory while walking, offline**.
Stop to rebuild the complete saved recording. Export its raw IMU ZIP for backup or optional
Python analysis. Garage navigation uses motion and pressure sensors. GPS is optional
for outdoor calibration and testing. Version 0.6.8 adds a trained step-length model
for comparison on saved recordings. The app runs locally without an account or map.
The 0.6.9 diagnostics APK also records an optional, nonmagnetic relative heading
stream in the field presets. [Compare both streams after export](docs/heading_capture.md).
In 0.6.16, garage return tracking compares ordinary and relative headings against the already-walked route prefix. The heading-up find-car view shows the saved route, live position, car position and relative heights together. Recent climbs or descents are marked with their estimated elevation change.
[Visual return and playback](docs/visual_route.md).
Relative barometric height and reversed outbound height monitoring are available
without floor heights or floor labels. Version 0.5.0 adds automatic step-length
estimation, optional distance calibration and prototype 3D return guidance.

## Repository

```text
android/
  app/src/main/java/edu/utdallas/parkback/
    MainActivity.kt       native controls, permission, lifecycle, SAF export
    SensorRecorder.kt     sensor/file worker, metadata and completed ZIP
    CsvSchema.kt          versioned CSV serialization
    RecordingReader.kt    bounded, validated private ZIP reader
    PdrReconstructor.kt   on-phone PDR and acceleration fallback
    LivePdrTracker.kt     incremental live PDR, causal fallback, diagnostics
    TrajectoryView.kt     native Canvas trajectory preview
    RelativeHeight.kt     continuous barometric height and reverse reference
    HeightProfileView.kt  live height and return comparison plot
    StepLengthEstimator.kt  automatic per-step amplitude scale/calibration
    LearnedStepModel.kt  on-device evaluation of the supervised step-length model
    ReturnNavigator.kt    ordered reverse XYZ route and guidance
    Navigation3DView.kt   saved/current 3D route projection
  app/src/test/           JVM serialization, reader and PDR tests
  gradle/wrapper/         pinned Gradle wrapper (8.9)
analysis/
  pdr.py                  validation, step/heading synchronization, integration
  reconstruct.py          command-line CSV/PNG/summary output
  height.py               relative height without floor assumptions
  step_length.py          matching amplitude heuristic for optional offline use
  check_recording.py      automated sensor consistency and height report
  make_synthetic.py       deterministic SOFTWARE-ONLY test fixture generator
  final_corpus.py        real-recording audit, route-split regression and scoring
  fixtures/synthetic_l.zip
  tests/test_pdr.py
  requirements.txt
docs/
  requirements.md         requirements, acceptance criteria, risks and tests
  architecture.md         modules, exact export schema and coordinate convention
  experiment_plan.md      first phone/garage procedure, ground truth and future ML
  validation.md           checks actually executed and remaining device gates
  relative_height_and_checks.md  return comparison, algorithms and limitations
  stride_and_3d_navigation.md    auto scale and exit-to-car workflow
```

## Build and install Android

Use Android Studio with **JDK 17**, **Android SDK Platform 35** and **Build Tools
35.0.0** installed through SDK Manager. The project uses AGP 8.7.3, Kotlin 2.0.21
and Gradle 8.9. Android 8.0/API 26 or newer is required. No third-party runtime UI
libraries are needed. This is a local course APK, not a store release.

Open the `android/` directory in Android Studio, let Gradle sync, accept SDK terms
in SDK Manager as needed, connect your phone with USB debugging enabled, select
it and press Run. Alternatively, with JAVA_HOME pointing at JDK 17 and ANDROID_HOME
pointing at your SDK, run in PowerShell from the repository root:

```powershell
cd android
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
.\gradlew.bat :app:installDebug
cd ..
```

The APK is `android/app/build/outputs/apk/debug/app-debug.apk`. If installing
manually, transfer it to the phone and allow that file manager to install apps.
On macOS/Linux, use `sh gradlew` inside android/ instead of gradlew.bat. A fresh
build needs Internet access for Gradle/Maven dependencies. Do not commit SDK
paths or signing keys. A physical-device run is still required even if builds pass.

## Phone collection and export

1. Open **ParkBack**. Hold the phone in portrait, approximately **flat, screen
   up, physical top edge pointing in your walking direction**. Keep this pose
   throughout corners. Start with a short indoor smoke recording before a garage
   trial; see [the full field procedure](docs/experiment_plan.md).
2. At the parked car, tap **Start Recording** and allow **Physical activity** if
   requested. Denial skips Step Detector and permits acceleration fallback.
   Missing/denied sensors are shown explicitly. Rotation Vector is necessary for
   this baseline; Step Detector or accelerometer must provide steps.
3. Wait 3–5 seconds. Check that continuous sensor counts increase. Step count
   events only appear while moving. The app scrolls to the LIVE plot; heading
   and its purple arrow can change while standing, but the path only advances
   when steps are detected. Duration advances and the screen stays awake.
4. Walk to the exit. Begin with one floor for the horizontal PDR smoke check;
   relative-height monitoring can also record stairs, ramps or elevators, without
   a floor model. Keep phone and torso aligned; use waypoint,
   turn, Walking/Stationary annotation buttons if practical. Labels mark approximate
   button time. Keep the app in the foreground during regular recording.
   Observe live detected/plotted/pending/skipped counts and heading/sample age;
   the Start/Stop controls stay pinned below the scrolling plot/details.
5. Stand still briefly, tap **Stop Recording**, and wait for **Saved**. Going Home,
   locking the screen, or leaving the foreground also requests a stop/save for
   regular recording. A GPS test keeps recording until stopped from ParkBack or
   its notification. Force-killing or rebooting can interrupt a recording.
6. The app automatically reconstructs the saved recording and scrolls to its
   trajectory preview. Inspect the path, step count, estimated length, endpoint
   and warnings immediately. No transfer or Internet is needed.
7. To keep a separate backup, tap **Export latest recording ZIP**, choose a folder/file using Android's
   file picker (for example Downloads), and wait for **Export complete**. Cancel
   or export failure leaves the private completed ZIP available for retry. Save
   every session before starting another; the UI exposes only the latest ZIP.
8. Optionally transfer the ZIP to your computer via USB/file transfer, for example into
   `recordings/`. Keep the original unchanged. Uninstall/clear app data deletes
   private copies, but independently exported files remain.

ZIP members are `sensors.csv` and `metadata.json`, with `gps.csv` in GPS test mode.
Sensors use original monotonic
nanosecond timestamps; annotations share that clock. Device/sensor capabilities,
sampling requests, counts and the exact CSV schema are included in metadata.
Precise location is requested only when starting a GPS test.

## Development GPS reference for IMU

Enable **GPS test recording**, turn on Android Location and allow **Precise**
location and Physical activity. Start outdoors from the visible app and wait for
**GPS ready (±… m)** above the Start/Stop buttons. The pressure height has its
own baseline. Walk at your usual pace for a minute or two. After stopping, tap
**Calibrate step length from latest GPS walk** to save a fixed metres-per-step
estimate from matching GPS distances and hardware steps. The route can include
turns. Turn off **GPS test recording** for normal use. A test ZIP includes
precise coordinates and can be exported for offline analysis.

Use development GPS recordings to estimate step length, heading correction,
and the scale of barometric height changes. Include a route with a
reliable elevation change. Evaluate on a separate recording, then use the
validated values with GPS test recording disabled in normal use.

```powershell
python analysis/calibrate_imu.py fit dev1.zip dev2.zip --output imu_profile.json
python analysis/calibrate_imu.py evaluate validation.zip --profile imu_profile.json --output validation_report.json
python analysis/calibrate_imu.py apply indoor_imu.zip --profile imu_profile.json --output results/imu_only
```

The evaluation compares two IMU-only reconstructions against GPS after they
have been generated. See [GPS test and analysis details](docs/gps_test.md)
for evaluation alignment, setting verified parameters and the older
single-session GPS overlay diagnostic.

## On-phone reconstruction

During recording, **LIVE trajectory (provisional)** refreshes at a target 4 Hz
without rereading files or replaying the whole session. The purple arrow shows
the current phone-top heading at the last plotted point; turning in place does
not create displacement. Magnetic north stays up, east stays right. Read:

- **Detected**: hardware detector events or causal acceleration peaks, not a
  ground-truth count. **Plotted**: steps with usable heading. **Pending**: waiting
  briefly for orientation. **Skipped**: steps that could not be placed; path is
  incomplete, so its distance excludes those steps.
- **Heading/sample age/accuracy**: phone heading, age of the most recent rotation
  sample and Android's accuracy flag. A purple arrow is hidden for invalid/stale
  heading (>0.5 s). An accuracy flag does not establish a measured angular error.
- **Last step event age**: includes hardware delivery/filter delay; zero events
  can also mean standing still. Registered silent hardware is not auto-switched.
- **Acceleration check**: hardware mode also runs the causal acceleration detector
  and displays its count beside hardware steps. Disagreement prompts inspection;
  neither stream is independent ground truth.

Choose step length/source **before Start**; these settings stay fixed for that
recording and are described in metadata.live_preview. Hardware steps use their
event timestamps and up to 10 seconds of orientation history to handle delayed
callbacks. A new step can wait up to 250 ms for an orientation bracket; all
interpolations/endpoint holds remain limited to 0.5 s. Device sensor delivery and
rendering can add delay, so this is not a hard real-time guarantee.

Live acceleration fallback is explicitly **accelerometer_causal**: a forward-only
50 Hz SOS filter, >=0.8 m/s² rise, >=0.4 fall and >=0.3 s peak spacing. Slow/gapped
input (>50 ms between samples) resets that filter. The offline/post-stop filter
uses forward/backward zero-phase processing, so step timing/counts and the final
path can differ. Neither heuristic is a trained or field-validated model. Live
fallback currently detects 19 of the shared fixture's 20 ideal steps: the first
forward-filter peak rises 0.745 m/s², below the fixed 0.8 threshold; post-stop
detects all 20. This startup miss is documented/tested, not repaired by tuning to
the fixture. Prefer hardware Step Detector where available.
Live
preview retains at most 10,000 plotted steps; counts/logging continue with a warning
after the cap. Preview errors do not stop raw recording.

After Stop, the **Saved recording reconstruction** section shows an auto-fitted
path with equal metre scales, a green car/start point, a red end cross, a grid
and scale bar. Magnetic north is up, east is right. Step count, selected source,
step length, estimated route length, endpoint and quality warnings appear below.
Zero steps shows only the origin and an explicit warning.

The default step length is **0.7 m**. Enter an independently calibrated value in
**Step length (metres per step)** and tap **Rebuild latest path on phone** to
recalculate without walking again. Auto selection uses a registered Step Detector;
missing/denied/failed registration uses acceleration fallback. If a registered
detector remains silent, explicitly select **Use accelerometer steps** to try the
same heuristic fallback. This does not correct heading or prove step accuracy.

Reopening the app rebuilds the latest private recording. Configuration/rebuild
controls are disabled while recording, saving or calculating, and hidden during
recording/saving; the live plot remains visible. Incremental live computation runs on the sensor
worker; post-stop calculations and ZIP reading run on an I/O worker. A preview
error leaves the saved recording exportable.
No new production dependency or network permission is needed.

The post-stop Kotlin implementation uses the same quaternion top-edge projection, bounded
circular heading interpolation (0.5 s), fixed-step integration and default
acceleration filter/peak thresholds as the Python baseline. Exact numerical
equivalence for every possible waveform is not claimed. Equal-height peak ties
may be resolved differently; use exported raw data for repeatable offline analysis.
Phone preview is capped at 64 MiB of CSV and 200,000 retained samples to bound
memory; longer recordings can still be exported for Python analysis. The phone
view is not saved into or added to the version-1 raw ZIP. ParkBack retains the
saved fixed step length and IMU step-length mode across launches. The app
starts with 0.7 m/step in fixed mode before any settings are saved.

Android checks for a continuous acceleration cadence immediately before
the first hardware steps. It can recover steps missed while the hardware
detector starts. It uses the same check for live and saved phone previews.
Since 0.6.4, fixed-length mode gives weaker recovered pulses a shorter
displacement based on the matched first hardware pulse. The configured
length still applies to hardware steps. Amplitude-based mode already
computes its own per-step lengths.
Tap **Rebuild latest path with current settings** to apply the check to an
older recording. Raw hardware events stay in the ZIP, and the Python CLI
still reconstructs from those events. GPS is unnecessary for this check.

## Acceleration-based step length and 3D Find Car

Enable **Estimate step length automatically (IMU heuristic)** to estimate each
step from acceleration amplitude. Its default scale is **uncalibrated**. For
personal calibration, record a separate measured level walk of at least ten
detected steps, enter its distance (3–200 m), then tap **Calibrate auto scale
from latest walk**. No manual step counting is required. Manual length remains
the fallback; weak/gapped signals and clipped lengths are explicitly reported.
This estimates metres per footstep, not a two-foot gait stride.

Record car to exit normally. At the same saved exit, enable **Find car: reverse
saved 3D route**, then **Start Find Car**, and stand still three seconds.
Blue is the reverse reference, orange is the independent current trail and green
is the car. Prompts show left/right/up/down, estimated remaining distance and
horizontal/height disagreement. Keep top edge forward. No floor heights needed.
Near-car output requests visual confirmation; this is unvalidated PDR guidance.
Missing outbound barometer degrades explicitly to 2D. Missing/stale current
height pauses 3D guidance. Update without uninstalling to retain private routes.

[Detailed workflow, algorithms and limitations](docs/stride_and_3d_navigation.md).
For optional Python reconstruction matching saved length settings:

    python analysis/reconstruct.py recording.zip --length-mode recorded --output results/walk

## Relative height and return monitoring

No floor heights or floor numbers are entered. With a barometer, stand still for
three seconds after Start to set a local zero; the height curve updates even
without steps or usable heading. Gaps and unavailable pressure are reported.
Planar fixed-stride PDR still approximates horizontal distance on stairs/ramps.

For the outbound walk (car to exit), leave **Find car: reverse saved 3D route**
unchecked. Stop/save at the exit. To monitor the return, start physically at
that endpoint, check the return option, Start and stand three
seconds again. **Blue** is the reversed saved height, zeroed at the exit;
**orange** is current relative height. Keep the phone at a consistent height.
Update without uninstalling or clearing app data to preserve private recordings.

Comparison uses detected-step progress when available. Elevator segments can
span many heights at one step index; an expected range is shown. A no-step
reference uses time and warns about pacing. Pressure drift and count errors
remain; matching curves do not prove location or arrival.

For automatic inspection of an exported ZIP, run:

    python analysis/check_recording.py recording.zip --output results/check

This exports sensor/count/heading consistency diagnostics plus height CSV/PNG.
Counts and gyro/RV agreement cannot establish physical accuracy. See
[workflow and check definitions](docs/relative_height_and_checks.md) and
[the supplied record's report](results/first-field/automatic-check/check_report.json).
The phone already shows live height and parallel step counts; a PC is optional.

## Optional computer reconstruction

Python 3.10+; create an environment once:

```powershell
python -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install -r analysis/requirements.txt
python analysis/reconstruct.py recordings/your_recording.zip --step-length 0.7 --output results/your_walk
```

On macOS/Linux activate with `source .venv/bin/activate`. Outputs:

- `trajectory.csv`: original step timestamp_ns, elapsed_s, step_index,
  heading_deg, east_m, north_m. Row zero is the car/origin; heading is blank there.
- `trajectory.png`: equal-scale 2D estimated walk, green start and red end.
- `summary.json`: input/session, synthetic flag, counts, source, parameters,
  estimated distance/endpoint and warnings.

Axes are metres east/north in Android's **magnetic** world frame. Heading is
clockwise from magnetic north. Each plotted step travels the fixed step length.
The top edge's horizontal direction represents pedestrian heading only under the
specified grip. The plot is an estimate with accumulating errors, not a map or
verified route back to the car. Default 0.7 m is an assumption; use an independently
measured stride calibration if available. Steel/vehicles can distort heading.
Gyro integration alone is not used as absolute orientation; drift is not solved.

`--step-source auto` prefers a registered Step Detector. If it registered but
reported zero events, output is the origin with a warning. To explicitly try the
heuristic fallback, use `--step-source accelerometer`. Fallback needs >=20 Hz
accelerometer with no gaps >0.25 s and at least one second; shaking may cause
false steps. `--accel-prominence 0.8` controls its peak prominence in m/s².
`--max-heading-gap 0.5` bounds orientation interpolation and edge holds in seconds.
Do not increase it merely to conceal missing sensor data. Missing Rotation Vector,
invalid ZIP/schema/counts or unusable timing fails with an error and exit code 2.

## Software correctness tests

```powershell
python -m pytest -q
python analysis/reconstruct.py analysis/fixtures/synthetic_l.zip --step-length 0.7 --output results/synthetic
```

Expected synthetic output: **20 steps, 14 m total, endpoint (7 m east, 7 m north)**.
The fixture has 10 north steps then 10 east steps and uses the Android export
schema. It is clearly marked SYNTHETIC in metadata, CLI and plot. It verifies
software behavior only, not sensor performance or real navigation accuracy.
The Android JVM tests read this same ZIP and verify both detector and acceleration
reconstructions, nanosecond precision, invalid data and parameter changes.
Regenerate with `python analysis/make_synthetic.py`; no API calls or ML generation
are involved. Tests also exercise an accelerometer-only synthetic variant.

See [validation evidence](docs/validation.md) for software checks and historical
phone gates. The [final field evaluation](results/final-corpus/README.md) indexes
the 12 real recordings, outdoor holdout, and paired GPS-off garage replay.

## Learned step length and limitations

Version 0.6.8 includes a supervised two-feature ridge regression trained on
32 GPS-referenced walking segments from five development recordings. Open
`录制历史`, select a recording, and tap `ML 步长对照` to use cadence and acceleration
to estimate its individual step lengths offline. On the held-out O2 walk the
start-to-end gap was 3.41 m with ML and 4.91 m with the O1-calibrated fixed length.
Path RMSE against 162 phone GPS fixes was 5.48 m with ML and 4.60 m with fixed
length. The garage presets use the calibrated fixed length when available.

Future motion/turn recognition needs real synchronized IMU sessions plus reviewed
turn/motion interval labels, independent observer/video evidence, device/pose and
participant/session identifiers. Evaluate on held-out sessions/participants;
never use synthetic fixtures or PDR estimates as real ground truth. See the
[experiment plan](docs/experiment_plan.md) for labels, metrics and split rules.

Relative-height monitoring and prototype 3D return prompts are implemented.
Automatic floor identification and VLM landmarks remain future work.
Stride estimation error, missed/extra steps, phone alignment, magnetic
interference and fusion drift remain limitations. Sensor availability and timing
vary by phone. Completed sessions are browsable in recording history. An active
session can be lost if Android force-stops the app before it finishes saving.
