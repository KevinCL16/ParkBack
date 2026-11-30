# ParkBack architecture and recording contract

## Components

```text
Native MainActivity (UI, permission, lifecycle, SAF)
    -> SensorRecorder (one HandlerThread)
        -> SensorManager callbacks on that same thread
        -> LivePdrTracker -> immutable live snapshot at 4 Hz -> TrajectoryView/UI
            -> RelativeHeightTracker -> HeightProfileView (independent of heading/steps)
        -> buffered private sensors.csv + metadata.json
        -> atomic completed ZIP rename
    -> export worker copies completed ZIP to a SAF URI
    -> same I/O worker reads latest completed ZIP using RecordingReader
        -> PdrReconstructor (pure Kotlin math)
        -> TrajectoryView (native Canvas, rendered on UI thread)

recording.zip -> analysis/pdr.py validation
              -> step selection + heading synchronization
              -> fixed-length 2D integration
              -> analysis/reconstruct.py CSV / PNG / JSON
```

MainActivity owns the UI state and binds to RecordingService, which owns the
recorder. Stop follows Start on the same FIFO worker. Leaving the app requests
Stop for regular sessions. For an opted-in GPS test, the service starts while
the activity is visible, promotes itself to a location foreground service
and holds a partial wake lock until save or failure. It survives the Activity
being hidden or recreated. Both GPS and IMU callbacks run on the recorder
worker. Portrait UI avoids routine rotation changes.

Registration, event handling, annotations, flushing, metadata and ZIP work share
one HandlerThread. Android can reuse SensorEvent buffers, so callbacks consume
them immediately on that thread. UI updates carry status strings once per second.
Each continuous stream shows a stale-data warning after three seconds without an
event; steps are event-driven. Every second of sensor callbacks flushes the CSV.
On clean stop, listeners are removed, the writer is closed, metadata is finalized,
and a temporary ZIP is finished, flushed and synced before rename to .zip.
Errors retain partial private files and report the session as non-exportable.

Private sessions live in files/recordings/<UUID>/. Completed ZIPs live beside
those directories. Sessions are retained; there is no automatic deletion.
Only the latest completed ZIP is exposed in this MVP UI, including after restart.
Export each trial before starting the next. Uninstall/clearing app storage deletes
private recordings. SAF destination files survive independently. No Internet,
location, external-storage or high-sampling-rate permission is requested.

After a successful stop/save, MainActivity reconstructs the completed ZIP on its
I/O executor, then shows the path, start/end, metre grid/scale, steps, source,
estimated length, endpoint and warnings. The latest ZIP is also rebuilt on launch.
Users can change step length (default 0.7 m) or explicitly force acceleration
steps and rebuild. No raw samples or ZIP members are modified. Optional reverse
height monitoring is described below. Settings are retained by the Activity
saved-state Bundle; a fresh launch defaults to 0.7 m/auto.

RecordingReader validates version/time-base/pose, columns, finite values,
arities, counts and registration. It retains rotation, step and pressure events,
plus acceleration when needed, with a 64 MiB CSV and 200,000 retained-sample
limit. Preview failure preserves export access. Relevant stream duplicates and
heading gaps are rejected by PdrReconstructor. Python remains the stricter
general-purpose export validator and supports larger files. The native view
auto-fits the local ENU path with identical horizontal/vertical metre scales;
screen Y is inverted to draw magnetic north upward. Descriptive text also
exposes the numeric result to accessibility services.

## Live recording path (0.3.0)

LivePdrTracker runs incrementally on the recorder HandlerThread, consuming only
received events, not CSV reads or full-session reconstructions. Hardware steps
retain their event timestamps. Up to 10 seconds/4096 rotation samples support
late detector delivery; the queue is capped at 64 pending steps. Allow 250 ms
from step receipt for an orientation bracket, then use a <=0.5 s bounded endpoint
hold or skip the step. Interpolation uses shortest circular heading differences
and integer ns subtraction. Invalid poses are retained as invalid heading entries
so live interpolation cannot bridge through them. Missing/stale current heading
removes the arrow; detected and plotted/skipped counts remain distinct. Skipped
displacements are not recovered, so the live path is explicitly incomplete.

Snapshots copy only the trail (capped at 10,000 plotted steps) and small status
fields at a target 250 ms interval. Sensor-status strings still update at 1 Hz.
Rendering/state changes stay on the main thread. The chart is visible during
recording; configuration is fixed, and Start/Stop controls remain outside the
scrolling panel. The purple arrow depicts current phone heading, not a route-to-car
instruction. Heading changes without steps do not add trajectory points.

The live fallback uses the shared SOS coefficients in a stateful forward-only
filter at 50 Hz, with 0.8 m/s² rise, 0.4 fall and 0.3 s minimum peak spacing.
Input gaps >50 ms reset its filter and warn rather than synthesizing a slow
stream. This causal heuristic has filter/confirmation latency and differs from
post-stop zero-phase peak finding; no field accuracy equivalence is claimed.
Its source is accelerometer_causal; post-stop remains accelerometer. A preview
exception disables only preview, warns on-screen and records live_preview_error;
logging, Stop/save and export remain available. No production dependency added.

Version-1 metadata adds an optional live_preview object describing algorithm
causal_pdr_v1, step length/source, update period, wait/gap bounds and history.
Raw CSV fields/timestamps, calibration assumptions and ZIP members do not change.
Stop still runs the complete existing reconstruction and may revise the live
estimate. Original 0.1/0.2 exports remain readable. No live event receipt timestamps
are exported, so old recordings cannot establish actual UI/sensor delivery latency.

## Relative height and automated checks (0.4.0)

RelativeHeightTracker independently consumes pressure on the sensor worker.
Continuous three-second median calibration, a causal one-second pressure filter
and the standard barometric altitude difference produce relative metres; no
floor model is used. Gaps over two seconds reset calibration/filtering as
appropriate and break the plotted line. Preview retains at most 20,000 points.
HeightProfileView renders current orange and reversed reference blue curves.
Stopped height reconstruction remains available if horizontal PDR fails.

MainActivity loads the latest outbound ZIP off the UI thread before return Start.
A prior return follows its original outbound UUID, bounded to canonical UUID
siblings in private storage. Endpoint pressure must be fresh within two seconds.
Leaving the foreground cancels preparation. The reference is reversed and
zeroed at its end; the new session sets its own zero. Detected-step progress is
preferred, with a range for repeated indices (elevator motion); a no-step
reference uses elapsed time with a pacing warning. No automatic arrival is inferred.

Optional metadata adds relative_height settings, return_reference_session_id
and best-effort live_diagnostics on clean Stop. CSV/schema version and the two
ZIP members remain unchanged. Hardware mode runs causal acceleration as a
parallel diagnostic only; the primary hardware-driven PDR is unchanged.

analysis/check_recording.py uses the existing strict reader, offline acceleration
detector, pressure algorithm in analysis/height.py and synchronized gyro/RV
heading-change residuals. This is internal consistency inspection, with no
ground-truth accuracy claim. Definitions/limits:
[relative height and checks](relative_height_and_checks.md).

## Version-1 ZIP contract

Required UTF-8 root members are `sensors.csv` and `metadata.json`. GPS test
sessions add `gps.csv` and a corresponding `gps` metadata object. The Python
reader limits uncompressed sensor CSV to 512 MiB, GPS CSV to 16 MiB and metadata
to 1 MiB. The [GPS test contract](gps_test.md) describes the optional stream.

CSV header, exact order:

```csv
timestamp_ns,sensor_type,accuracy,value_count,value_0,value_1,value_2,value_3,value_4,annotation
```

| Column | Meaning |
|---|---|
| timestamp_ns | Original SensorEvent.timestamp, signed int64 nonnegative ns since boot including suspend; annotations use SystemClock.elapsedRealtimeNanos(). Never UTC or arrival time. |
| sensor_type | accelerometer, gyroscope, magnetometer, rotation_vector, step_detector, pressure, annotation; optional game_rotation_vector |
| accuracy | Android event accuracy: -1 no contact/not applicable, 0 unreliable, 1 low, 2 medium, 3 high. Annotation uses -1. |
| value_count | Number of raw values, 0–5. |
| value_0 … value_4 | Raw float components; unused fields empty. No preprocessing on phone. |
| annotation | Empty for sensors; CSV-quoted label for annotations. |

| Stream | Values / units |
|---|---|
| accelerometer | x,y,z in m/s² including gravity |
| gyroscope | x,y,z angular rate in rad/s |
| magnetometer | x,y,z in microtesla |
| rotation_vector | x,y,z quaternion vector part; optional w; optional fifth heading accuracy in rad (Android may use -1 if unavailable). No Euler angles stored. |
| game_rotation_vector | x,y,z and optional w in the sensor's relative frame. Preserve a fifth component if supplied. It is reserved and carries no heading accuracy. Field-test presets request this stream at 50 Hz when supported. |
| step_detector | One event per step, value_0 = 1 |
| pressure | value_0 in hPa; raw input for continuous relative barometric height |
| annotation | No values; session_start, session_stop, waypoint, turn_left, turn_right, walking, stationary |

Rows follow callback/worker order. Global cross-stream timestamp ordering is not
guaranteed. Python performs a stable timestamp sort, rejects duplicate timestamps
within a sensor stream and preserves every timestamp as int64. Sensor samples
predating session start are excluded and counted in metadata. Button time is
captured on the UI thread before enqueueing, using the same time base.

Metadata describes:

- schema_version=1, session_id (random UUID), synthetic=false, complete=true,
  app_version, started_at_utc (context only), stop_reason.
- start_elapsed_realtime_ns, end_elapsed_realtime_ns, duration_ns,
  time_base=elapsed_realtime_ns, ignored_pre_start_events.
- phone_pose=flat_screen_up_top_edge_forward,
  coordinate_frame=east_north_up_magnetic.
- device: manufacturer, model, android_release, sdk_int. No unique device ID,
  location or personal information is collected.
- activity_recognition_granted (effective permission; true before API 29).
- sensors: one entry for each of the original six streams, including missing
  hardware. Starting with 0.6.9 a seventh entry describes the optional Game
  Rotation Vector. Older recordings omit that entry. sensor_type, android_type,
  available, registered, status,
  sampling_period_us, max_report_latency_us=0, units, event_count. Present hardware
  adds name, vendor, version, min_delay_us, resolution; observed samples add
  last_accuracy and last_timestamp_ns. status is registered, unavailable,
  permission_denied or registration_failed. For the optional stream a regular
  recording can set not_requested. Malformed optional events are counted in
  discarded_invalid_events and skipped.
- csv_schema: exact columns, timestamp_unit, empty_values, accuracy mapping,
  rotation_vector component description, plus game_rotation_vector on 0.6.9.
- navigation_ui_trace: linked G-return recordings in 0.6.10 describe the number
  of updates applied to the return UI, first and last update times, and number
  of transitions. Each new displayed cue is stored as a `nav_ui:` annotation
  on the same elapsed-realtime clock. Use the arrival and observed-turn marks
  to compare timing. Older sessions omit this metadata.

The reader verifies session bounds, duration, metadata counts/registration,
column order, stream arity, finite used values, blank unused values, accuracy
codes and step values. Missing unused streams are allowed; missing orientation or
the selected step source prevents reconstruction. Truncation/count mismatches fail.

## PDR convention and algorithm

Android device axes are +X right, +Y toward the top edge, +Z out of the screen.
Navigation and saved previews use the magnetically referenced TYPE_ROTATION_VECTOR.
The quaternion maps device coordinates into East/North/Up. The implementation
rotates device +Y, then calculates heading `atan2(forward_east, forward_north)`.
Heading is clockwise from magnetic north. This accounts for the agreed holding
pose: the pedestrian's forward direction is the horizontal projection of +Y.
A top edge nearly vertical is rejected. The algorithm cannot independently
verify that the user actually obeyed the holding instructions.

The field-test diagnostic compares Game Rotation Vector and Rotation Vector on
the same monotonic time axis, anchoring both angular traces at their first valid
overlap. Game Rotation Vector uses a relative reference that can drift. The
comparison measures disagreement between two phone streams under the same pose,
and needs an independent reference to measure heading error. [Android sensor specification](https://source.android.com/docs/core/interaction/sensors/sensor-types#game_rotation_vector)

Use hardware step events when registration succeeded. An empty registered
detector yields zero steps with a warning; it is not silently replaced.
`--step-source accelerometer` is an explicit override. Auto fallback applies only
when Step Detector could not register (missing/permission denied/failure).

Acceleration fallback subtracts no arbitrary axis gravity: take acceleration
magnitude, resample to 50 Hz, apply a second-order 0.7–3 Hz zero-phase Butterworth
bandpass, and detect peaks at least 0.3 s apart with default prominence 0.8 m/s².
Require median input interval <=0.05 s, no gap >0.25 s and at least one second.
This heuristic is not trained or validated for garages. Filtering may shift or
distort edge steps and shaking can cause false positives.

The on-phone fallback ports this default configuration to Kotlin: fixed 50 Hz
second-order SOS coefficients and steady-state initial conditions, 15-sample
odd padding and forward/backward filtering, then local peaks separated by at
least 15 samples and prominence >=0.8 m/s². Coefficients come from SciPy's existing
baseline design, not learned data. Equal-height peak-distance ties may differ
from SciPy; waveform-wide numerical equivalence is not claimed. The shared L
fixture tests detector and fallback step times, counts and positions on the JVM.

At each step, linearly interpolate **unwrapped circular heading** between rotation
samples. Use integer ns subtraction before float conversion; never convert large
absolute ns to float first. Offline interpolation uses samples on both sides.
Reject internal bracketing gaps >0.5 s; outside stream bounds, hold the endpoint
only within 0.5 s. Both bounds are configurable with --max-heading-gap.

For fixed step length L (default 0.7 m), integrate:

```text
east[k]  = east[k-1]  + L * sin(heading[k])
north[k] = north[k-1] + L * cos(heading[k])
```

Car/start is (0,0); plotted north is magnetic, not geographic. A rigid global
rotation preserves route shape but is not a magnetic-distortion correction.
Gyroscope integration alone supplies no reliable absolute heading and is not
used as a replacement. Raw gyro/magnetic signals remain available for later
diagnostics/ML. Stride variation, detector error, phone misalignment, fusion lag,
magnetic distortion and orientation drift accumulate without a map or external
correction. The baseline does not solve IMU drift.

## Automatic length and 3D return (0.5.0)

StepLengthEstimator supplies each PDR step with an optional causal amplitude
estimate. The fixed/manual baseline stays the default and supplies fallback.
PdrResult carries individual lengths and sums them for distance. Live and saved
hardware-step paths use the same event-time window. Optional known-distance
calibration stores scale/source preferences and metadata; it is not ML.

ReturnRoute3D builds a reversed ENU/height node sequence from the original
outbound recording using its recorded length settings. Height-only timestamps
hold XY until the next step. ReturnNavigator matches only nearby ordered
segments; current positions stay independent. Navigation3DView projects the
reference and current trail; UI text supplies turn/height/deviation cues.
Current stale/gapped inputs pause guidance. No floor model is introduced.

Details, thresholds and failure boundaries:
[automatic length and 3D navigation](stride_and_3d_navigation.md).

## Future interfaces

Basic reverse guidance consumes ordered trajectory nodes and causal current
estimates. A future model
may take synchronized IMU windows and produce turn/motion labels or corrections.
Retain original ZIPs, session identifiers, independent ground truth and label
timestamps. Split training/evaluation by participant/session/site; do not leak
windows from one recording into both sets. Continuous pressure-height monitoring
is available without floor assumptions. Learned correction, reliable global
relocalization and optional landmarks remain future work.

## Platform references

- [SensorEvent timestamp and raw values](https://developer.android.com/reference/android/hardware/SensorEvent)
- [Android motion sensors, rotation vector and Step Detector permission](https://developer.android.com/develop/sensors-and-location/sensors/sensors_motion)
- [SensorManager coordinate transforms](https://developer.android.com/reference/android/hardware/SensorManager)
- [AGP 8.7 build compatibility](https://developer.android.com/build/releases/agp-8-7-0-release-notes)
