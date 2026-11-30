# ParkBack pre-collection requirements

Scope: CS 6301 Mobile Computing, UT Dallas. A map-free Android sensor logger,
live/post-stop 2D PDR, continuous relative-height return monitoring and optional
Python reconstruction/consistency checks. One user-provided field ZIP has been inspected; no new collection or ML
training is performed by this implementation task.

## Functional requirements and acceptance criteria

| ID | Requirement | Acceptance criterion |
|---|---|---|
| F1 | Native Android/Kotlin, Android 8+ (API 26) | Debug APK builds; launcher opens on a supported phone. |
| F2 | Manual Start/Stop | Duration advances; stopping disables annotations and finishes private ZIP before export is enabled. |
| F3 | Accelerometer, Gyroscope, Magnetometer, Rotation Vector, Step Detector; optional Pressure | Each sensor displays availability/registration and event count. Missing hardware or permission does not crash recording. |
| F4 | Synchronized raw data | SensorEvent.timestamp retained as integer monotonic ns; annotation button uses elapsedRealtimeNanos; raw components, value count, event accuracy preserved. |
| F5 | Suitable sampling | Request 100 Hz accelerometer/gyro/rotation, 50 Hz magnetometer, event-driven steps, 5 Hz pressure, zero batching latency; actual rates are hardware-dependent. |
| F6 | Physical activity permission | Request ACTIVITY_RECOGNITION on API 29+; denied Step Detector explicitly reported; other streams remain usable. |
| F7 | Private storage and explicit export | Sensor/file I/O and ZIP creation occur on worker threads. SAF creates a user-selected ZIP with sensors.csv and metadata.json. No broad storage permission. |
| F8 | Clean session lifetime | Regular recording stops/saves when leaving the app. An explicitly enabled GPS test continues from a location foreground service until user stop. Completed ZIPs survive export cancellation/failure. |
| F9 | Manual labels | Waypoint, left/right turn, walking and stationary buttons write same-clock annotations; these are approximate labels. |
| F10 | Offline PDR | One Python command validates export, selects steps, aligns rotation headings, integrates fixed step length, produces trajectory.csv, trajectory.png and summary.json. |
| F11 | Step fallback | Registered Step Detector is preferred; unavailable/denied/failed registration uses accelerometer magnitude peaks. Explicit CLI override supports a malfunctioning detector. |
| F12 | Honest validation | Version-matching SYNTHETIC L-route executes end-to-end, with expected endpoint and step count. Unit tests cover malformed/missing streams and timestamp precision. |
| F13 | Immediate phone feedback | Stop/save automatically rebuilds a local path with start/end, metre grid, steps, distance, endpoint and warnings. Step length/source can be changed and rebuilt without modifying raw ZIP; latest session can be rebuilt after relaunch. No network/PC required. |
| F14 | Live recording feedback | During recording, update estimated path, current heading arrow, detected/plotted/pending/skipped counts, distance and sample/event age at a target 4 Hz. Stop stays visible; invalid/stale heading is flagged, raw logging survives preview failure. Causal fallback is labeled distinctly from post-stop processing. |
| F15 | Continuous relative height | With pressure, calibrate three continuous seconds and show relative metres live/post-stop, including zero-step vertical movement. Flag missing/stale/gapped pressure. No floor height or number required. |
| F16 | Reversed height monitoring | Optionally load saved outbound session, re-zero at its endpoint and compare with current return height. Preserve original session link. Show ambiguous height ranges/pacing limits; do not claim arrival. |
| F17 | Automated consistency inspection | Display hardware/causal acceleration counts on phone; CLI reports schema/gaps, hardware/offline acceleration disagreement and gyro/RV consistency. Always distinguish internal agreement from independently measured accuracy. |
| F18 | Automatic per-step length | Optional amplitude estimate uses past acceleration only, shows uncalibrated/fallback/clipping status, permits separate known-distance calibration without manual counting, preserves coefficient/source in metadata. |
| F19 | Exit-to-car 3D guidance | Reverse saved XY plus continuous relative height about the exit origin. Show unsnapped return trail, turn/vertical prompts, estimated remaining distance and disagreement. Ordered matching limits loop/floor jumps; stale inputs pause guidance. Near-car output requires 3D progress/proximity and visual confirmation. |
| F20 | Optional GPS test reference | Record GPS fixes on the IMU monotonic clock, including horizontal uncertainty, while the user-started test is active. Export an optional gps.csv and compare/correct the horizontal trajectory offline using vetted fixes and held-out assessment. |

## Constraints and contracts

- Local 2D PDR plus separate relative barometric height. Initial planar accuracy
  protocol remains single-floor; stair/ramp horizontal distance is approximate.
  Indoor PDR works without a floor model, GPS, network permissions, maps, or a server.
- Phone held approximately flat, screen facing up, portrait, top edge aligned
  with walking direction throughout the route, including turns. No pocket,
  arm swinging, independent phone rotation, or sideways walking.
- Baseline needs Rotation Vector samples and either usable Step Detector or
  sufficiently sampled accelerometer data. Other missing IMU streams limit
  future analysis and must be recorded as missing.
- All event times use one boot's elapsed-realtime ns; wall-clock UTC is session
  context only. No independent clocks or millisecond timestamp rounding.
- Save/export succeeds only with adequate private and destination storage.
  Buffered recording is not guaranteed to survive force-kill, reboot, or power
  loss. Interrupted raw files remain private; automatic recovery is out of scope.
- Local course prototype targets API 35; Play Store distribution is out of scope.

## Risks and mitigations

| Risk | Consequence / mitigation |
|---|---|
| Steel, cars and garage infrastructure distort magnetic heading | Bent/rotated route; inspect accuracy/status, repeat prescribed routes later, retain raw magnetometer and rotation data. No correction is claimed. |
| Phone/person heading mismatch | Displacement goes in wrong direction; enforce fixed pose and top-edge-forward protocol. |
| Variable stride and missed/extra steps | Accumulating distance error; record manual counts and calibrate step length on measured distance. |
| Sensor fusion delay, asynchronous delivery, gaps | Align by event time, interpolate circular heading with a bounded 0.5 s gap; reject unsupported gaps. |
| Unsupported sensors/denied permission | Visible warnings and metadata; acceleration fallback only where feasible. No gyro-only absolute heading substitution. |
| Export/provider/storage failure | Show failure; preserve completed private ZIP; allow re-export. |
| Process termination | Periodic buffer flush reduces exposure; no background guarantee. Export after each trial. |
| Inaccurate manual labels | Button timestamp differs from physical motion; collect video/observer labels for supervised evaluation later. |
| Pressure drift, airflow or phone height changes | Relative-height error; zero each session locally, expose gaps, use matched physical endpoints. No floor or drift correction claim. |
| Step progress ambiguous in vertical movement | Show expected height range or elapsed-time comparison; no unique position or arrival claim. |

## Validation plan

1. Python unit tests: strict schema, int64 ns, sorting, invalid values, missing
   sensors, quaternion heading, circular step synchronization, stale/gapped
   heading rejection, cardinal/L integration, acceleration fallback and no-motion.
2. Synthetic CLI: verify 20 steps, 14 m path length and (7,7) endpoint; verify PNG,
   CSV and summary generation. Synthetic results indicate software correctness only.
3. Android: Gradle debug build, JVM CSV serialization tests, Android lint.
   JVM reader/PDR tests also exercise the shared synthetic ZIP, rotation heading,
   ns precision, gap rejection, step-length scaling, detector/acceleration paths
   and incomplete/invalid data. Native Canvas rendering remains a phone check.
   Live tests cover delayed detector timestamps, bounded orientation wait,
   stale/invalid heading, rotation without displacement, immutable snapshots,
   memory cap, causal fallback and timestamp replay (not phone latency measurement).
4. Physical-phone gate: permission grant/denial, live stream counts, Start/Stop,
   Home/screen lock stop/save, SAF cancel/success/re-export, and a short real
   smoke recording. These device checks must be completed before a field trial.
5. Relative height/checks: calibration gaps, invalid pressure, large timestamps,
   rise/descent, no-step vertical motion, reverse end-zero, distinct pressure
   baselines, gap breaks and ambiguous progress. Physical return testing remains
   required; one supplied outbound recording cannot validate it.

## Future design boundaries

Relative-height monitoring, automatic step-length heuristics and prototype
reverse turn/vertical prompts are implemented; physical accuracy remains unmeasured.
Real timestamped labeled recordings may support motion-state/turn classification
or stride/correction models. Automatic floor identification and optional VLM landmark
recognition require separately approved designs and data. No trained ML model,
IMU drift solution or navigation accuracy claim is included.
