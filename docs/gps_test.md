# GPS reference for developing IMU-only navigation

GPS supplies outdoor reference measurements during development. Normal recording,
reconstruction and navigation use IMU and optional barometer data with Android
Location off. GPS-enabled sessions are optional development recordings.

ParkBack records GPS altitude for three-axis calibration. Enable **GPS test recording**,
start while ParkBack is visible and grant **Precise** location. Android Location
must be on. Allow notifications if you want **Stop recording** in the
notification. If notifications are disabled, reopen the app to stop.
The service keeps collecting GPS and IMU when you lock the phone or switch
apps. It ends when you stop the session. Mount or hold the phone in the same
forward-facing pose during a test. If motion data matters during the locked
portion, check the exported time ranges after the first trial.

## Calibrate step length on the phone

1. Start a **GPS test recording** outdoors. Grant **Precise** location and
   **Physical activity**. Wait for **GPS ready (±… m)** above the Start/Stop
   buttons before walking. **Waiting**, **weak** and **signal lost** indicate
   GPS is currently unsuitable. Pressure height readiness is independent.
2. Walk for a minute or two at your usual pace, holding the phone flat and
   facing forward. A regular outdoor route with turns works.
3. Stop and tap **Calibrate step length from latest GPS walk**. ParkBack shows
   the estimate, GPS distance and hardware steps used, and saves the fixed
   metres per step for new walks. Turn off **GPS test recording** for normal use.

The estimator compares GPS displacement with hardware step counts in the
same approximately 20-second windows. It rejects simulated fixes, horizontal
accuracy estimates above 8 m, fix gaps above 3 s, walking interruptions, short
displacements and windows with sharp turns. It needs at least two consistent
windows and 30 matched steps. It divides their total GPS distance by the matching
step count. This gives a per-footstep average for the phone pose and pace tested.
The existing acceleration-amplitude calibration is a separate option. A
successful GPS calibration selects fixed length and the hardware step detector.

## Collect heading and elevation references

Start outdoors in open sky, hold still for the pressure baseline, and wait
for **GPS ready**. Walk through several headings and include
an open-sky hill or ramp with meaningful elevation change on at least one
development recording and one separate evaluation recording. Pause at the
ends of the elevation segment to give the pressure filter time to settle.
Save separate recordings for fitting and evaluation. A flat walk can
contribute horizontally but lacks the signal for vertical calibration.

The standard IMU files are `sensors.csv` and `metadata.json`. Test mode adds
`gps.csv` even if the phone receives zero fixes. Each row has
`timestamp_ns,latitude_deg,longitude_deg,horizontal_accuracy_m,is_mock,altitude_wgs84_m,vertical_accuracy_m`.
Altitude is metres above the WGS84 ellipsoid. Missing altitude or accuracy
is blank. The older five-column ZIPs remain readable and lack elevation data.
GPS uses Android Location's elapsed-realtime nanoseconds on the same clock as
the sensor events. The GPS provider is requested at one-second intervals.
Actual fix frequency and accuracy depend on device and reception. ZIPs are
saved to private storage and the explicit Export action writes the chosen copy.
Share location-bearing exports only with the intended recipients.

## Fit on development walks and verify on a separate walk

Collect a few development walks and at least one separate validation walk with
the same phone, grip and step detector. Use a different route for validation.
In these recordings GPS acts as a reference label. The validation session may
contain GPS, but its points are only used after generating both IMU estimates.

```powershell
python analysis/calibrate_imu.py fit dev1.zip dev2.zip --output imu_profile.json
python analysis/calibrate_imu.py evaluate validation.zip --profile imu_profile.json --output validation_report.json
```

The profile estimates three quantities. A horizontal similarity fit on each
development walk estimates step length and heading bias. The profile carries
the median step length and circular mean heading correction, expressed
clockwise from the sensor heading. Conflicting heading offsets are rejected.
A vertical regression estimates the multiplier between barometric height
changes and GPS elevation changes, with a separate intercept per walk.
The intercept is discarded. By default vertical fitting requires at least
six usable fixes with reported vertical uncertainty at most 5 m, and a vertical
span of at least 8 m and at least twice the median reported uncertainty.
The GPS quality gates are heuristics and can still admit errors.

The evaluator rejects reusing a calibration recording or its linked return.
The baseline uses 0.70 m, no heading offset, and a height multiplier of 1.
Both trajectories are generated from IMU and barometer before scoring. The
first overlapping GPS fix anchors position for both, without rotating the
evaluation track. The report gives planar error, heading error, net distance
error, and vertical error when the validation walk has suitable elevation
data. A null vertical result means that axis remains untested. Measurements
describe agreement with the phone GPS reference, with its own uncertainty.

For normal use, set **Step length**, **Heading correction**, and **Barometric
height multiplier** in ParkBack from `step_length_m`, `heading_offset_deg`,
and `height_scale` after independent validation. Leave **GPS test recording**
and **Estimate step length automatically** unchecked. Use the same step
source as the profile. Start a new outbound walk to save those parameters;
its return inherits them. Replay automatically uses recorded parameters.
The explicit Rebuild button previews current settings.

```powershell
python analysis/calibrate_imu.py apply indoor_imu.zip --profile imu_profile.json --output results/imu_only
```

Apply exports `trajectory.csv` and `height.csv`. It also accepts
`--start-altitude-wgs84-m` if an independent WGS84 starting altitude is known and
the first three seconds were spent at that point. This anchors absolute
altitude offline with GPS off. Without a known start, the app and CLI report
relative height. Pressure changes and location-dependent magnetic interference
can limit transfer, especially in garages. The offline acceleration step
detector and live detector use different filters, so an acceleration-derived
profile needs additional phone validation.

## Inspect a single development recording

The earlier overlay tool remains available for diagnosing drift in the
recorded session:

```powershell
python analysis/gps_compare.py path/to/recording.zip --output results/gps_trial
```

- `trajectory.csv` contains magnetic-frame PDR coordinates, PDR after global
  alignment and scale, and the locally corrected horizontal coordinates.
- `gps_fixes.csv` labels fit, held-out and rejected fixes with their reported
  horizontal accuracy. It includes held-out residuals in metres.
- `summary.json` gives the fitted step scale and angle, accepted counts and
  held-out RMSE/median errors for rigid alignment, alignment with scale, and
  local correction. Open `paths.png` for the spatial overlay.

The comparison keeps non-mock fixes with reported horizontal accuracy no
greater than 8 m by default and rejects implausible short-interval jumps
relative to a 4 m/s walking limit plus the fixes' reported uncertainty. It
needs at least six usable fixes and 20 m of fitting GPS span. The rotation,
translation and step multiplier are fitted only on training points. The same
training points provide locally weighted residuals, which taper to zero beyond
12 seconds of a fix. The global alignment remains in the output where local
GPS support ends. The fit is for the exported session. It is not applied to
later sessions or live turn prompts. GPS altitude is outside this comparison.

Every third accepted fix is held out. Those errors describe this recording.
Adjacent fixes from the same phone can share multipath and timing errors.
Use the separate-session evaluator above before carrying any parameter into
normal use. Absolute accuracy needs surveyed markers or another independent
reference.
