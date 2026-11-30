# Pre-collection validation record

**Visual return APK 0.6.11:** Android build, lint and 92 Android JVM tests,
including the supplied field replay tests, passed. The APK shares 0.6.10's
signing certificate. Python has 78 passing tests. The APK's own Kotlin classes
replayed the original field data: in the two GPS-off paired sessions the live
visual return endpoint gaps changed from 6.02 to 4.86 m and from 6.58 to 3.62 m.
The raw 2,717-point reconstruction through the APK matches the preceding
release on all 12 field archives. The 0.6.11 screen and adjusted position still
need physical phone verification. [3D route operation](visual_route.md)

**Field-verification APK 0.6.10:** Android build, lint, and all 92 Android JVM
tests passed. The signing certificate matches 0.6.9. Python has 76 passing
tests. The 0.6.10 APK's reconstruction and navigator classes exactly reproduced
all input and output fields from the 0.6.9 archived replay, across three paired
returns and 1,388 navigation frames. A synthetic ZIP pair verified the cue-check
command's turn and arrival timing. The archived real garage pair reports
`ui_trace_absent`, matching its pre-0.6.10 metadata. Phone capture of the new
UI annotations remains to be checked. [Field-verification procedure](live_return_check.md)

**Diagnostics build 0.6.9:** Android `assembleDebug`, `lintDebug`, and all 90
Android JVM tests passed, including the enabled local field replay tests. The
APK signature matches 0.6.8. Python has 69 passing tests. Replaying the same 12
field ZIPs through the 0.6.9 Kotlin reader and reconstructor exactly matched the
frozen timestamp, coordinate, and step-length values on all 2,717 points.
Software-only tests exercise the optional sensor metadata, circular comparison,
gaps, and the command that writes the comparison CSV. All 12 recording archives
predate the new stream. Physical Game Rotation Vector registration and GPS-off
return navigation remain to be verified on a phone. See [the test procedure](heading_capture.md).

**Final release 0.6.8:** Android `assembleDebug`, `testDebugUnitTest` (88 passed)
and `lintDebug` succeeded with JDK 17 and Android SDK 35. `apksigner` verified
the installable package. The signing certificate matches the previous 0.6.7 APK.
Python has 62 passing tests. The Kotlin and Python learned replays of O2 agree on
all 314 timestamps and differ by less than `1e-8 m` at any point. Inference in
the APK uses the same model bytes tested in replay. The 12-recording field
evaluation was a desktop replay. Installation and interaction of 0.6.8 on a
phone remain to be checked. See the [final evaluation](../results/final-corpus/README.md).

**Historical validation on 2026-10-20, app 0.5.0**, adding automatic step length,
separate distance calibration and prototype 3D exit-to-car guidance.
Earlier logger/post-stop validation was on 2026-10-15 (0.1/0.2). Scope: software
correctness plus read-only inspection of **one user-provided 0.2.0 recording**.
The user reports a curved walk on a residential road and roughly matching phone
preview. No independently measured ground truth was supplied. No new physical
collection, emulator run or ML training/evaluation was performed by the agent;
**the new live/height/return UI remains unverified on a physical phone.**

## Final outcomes

| Check | Outcome | Evidence |
|---|---|---|
| Android :app:assembleDebug | PASS | APK and Gradle log below |
| Android :app:testDebugUnitTest | PASS: 68 tests, 0 failures/errors/skips, including provided-recording replay | JUnit XML/report below |
| Android :app:lintDebug | PASS: 0 errors, 61 warnings | Lint XML/HTML below |
| python -m pytest -q | PASS: 53 tests | Python log below |
| Native ZIP -> Kotlin PDR, detector and acceleration paths | PASS: shared L fixture, 20 steps, 14 m, (7 E, 7 N), exact expected step times in both paths | RecordingReaderTest |
| Live detector synthetic playback | PASS: 20 steps, (7 E, 7 N), updates before Stop | LivePdrTrackerTest |
| Live causal fallback synthetic playback | 19/20 fixture steps; known first-peak startup miss explicitly asserted, not tuned away | LivePdrTrackerTest and diagnostic below |
| Provided real ZIP -> unchanged Python baseline | PASS: 107 steps, 74.9 m assumed-stride path, (26.32 E, 26.07 N) endpoint | results/first-field/ |
| Provided real ZIP -> live timestamp playback | PASS: 107 steps, no skipped steps, step timestamps and positions match existing stopped baseline within 1e-8 m | LivePdrTrackerTest |
| Full synthetic ZIP -> CLI -> CSV/PNG/JSON | PASS: 20 steps, 14.00 m, endpoint (7.00 E, 7.00 N) | Synthetic log/output below |
| Synthetic plot visual inspection | PASS: north leg then east leg; equal metre axes; explicit SYNTHETIC title | trajectory.png |
| Relative height/calibration/reverse reference | PASS: 10 new native and 10 new Python checks; includes no-step vertical motion and gap breaks | RelativeHeightTest, test_checks.py |
| Automatic step length | PASS: 8 native + 6 Python tests; event time, fallback/clipping, calibration, integration, live/saved hardware agreement | StepLengthEstimatorTest, test_step_length.py |
| Ordered 3D return guidance | PASS: 11 native geometry/event tests + 2 ZIP integration additions | ReturnNavigatorTest, RecordingReaderTest |
| Provided real ZIP -> native live/stopped height | PASS: end height agrees within 1e-8 m; software replay only | LivePdrTrackerTest |
| Provided real ZIP -> automated consistency report | PASS: one validated input, no fitting; diagnostics below | automatic-check/check_report.json |
| Earlier 0.3.0 APK manifest inspection using aapt2 | Package/version/target and only ACTIVITY_RECOGNITION permission confirmed for that earlier APK | Historical check |

The 61 lint warnings comprise 54 SetTextI18n warnings (English prototype UI),
LockedOrientationActivity, DiscouragedApi (portrait lock), DataExtractionRules
(modern backup/transfer rules not explicitly customized; allowBackup=false is set),
three DrawAllocation warnings (native Canvas drawing), and MissingApplicationIcon (no custom icon).
These do not block the build; no lint
baseline or error suppression was introduced. Portrait is intentional for the
fixed phone-holding protocol. Localization, a branded icon, and OEM-specific
backup/transfer behavior have not been implemented or verified.

## Artifacts

- Installable debug APK: `android/app/build/outputs/apk/debug/app-debug.apk`
  (versionCode=5, versionName=0.5.0; 928,229 bytes at validation time).
- APK SHA-256:
  `dcc282085aa8042363a70b2a3871f3fa00c612a54efcc3ca929de7318a85e061`
- Current Android log: `.tooling/android-navigation-final.log` (BUILD SUCCESSFUL).
- Historical 0.4.0 Android log: `.tooling/android-height-verified.log`.
- Historical 0.3.0 Android log: `.tooling/android-live-final.log`.
- Historical 0.2.0 Android log: `.tooling/android-phone-preview-final.log`.
- Original 0.1.0 Android log: `.tooling/android-build-verified.log`.
- JVM test XML:
  `android/app/build/test-results/testDebugUnitTest/TEST-edu.utdallas.parkback.CsvSchemaTest.xml`,
  `TEST-edu.utdallas.parkback.PdrReconstructorTest.xml` and
  `TEST-edu.utdallas.parkback.RecordingReaderTest.xml`, plus
  `TEST-edu.utdallas.parkback.LivePdrTrackerTest.xml` and
  `TEST-edu.utdallas.parkback.RelativeHeightTest.xml`,
  `TEST-edu.utdallas.parkback.StepLengthEstimatorTest.xml` and
  `TEST-edu.utdallas.parkback.ReturnNavigatorTest.xml` (same directory).
- JVM HTML: `android/app/build/reports/tests/testDebugUnitTest/index.html`.
- Lint: `android/app/build/reports/lint-results-debug.xml` and
  `android/app/build/reports/lint-results-debug.html`.
- Python log: `.tooling/python-auto-length-verified.log` (53 passed);
  focused new-step checks: `.tooling/python-step-length-focused.log` (6 passed).
- Raw software fixture: `analysis/fixtures/synthetic_l.zip`.
- Synthetic execution stdout: `.tooling/synthetic-cli.log`.
- Reconstructed outputs: `results/synthetic/trajectory.csv`, `trajectory.png`,
  `summary.json`.

Build/results/tooling paths are intentionally git-ignored generated artifacts;
they exist in this delivered workspace. Source, tests and the synthetic ZIP are
the reproducible deliverables. No Git repository existed here; no commits or
history operations were performed.

## What the synthetic check actually tested

The deterministic `analysis/make_synthetic.py` generator uses the real Android
version-1 CSV/ZIP contract with synthetic=true. Its 14-second ideal route has
10 north steps and 10 east steps. Rotation quaternions rotate device +Y from
north to east between those legs. Nanosecond timestamps start above 2^53, so a
float-first timestamp parser would risk lost precision.

Input rows: 701 accelerometer, 701 gyro, 701 rotation vector, 351 magnetometer,
71 pressure, 20 steps and 3 annotations (2,548 total). The executed path is
`load_recording -> validate_recording -> rotation_headings -> detect_steps ->
synchronize_headings -> integrate_steps`, then CLI output/plot generation.
The evaluator is deterministic assertions in `analysis/tests/test_pdr.py`,
including the exact 20 steps, 14 m distance and (7,7) endpoint at L=0.7 m.
It also tests the generated missing-Step-Detector variant, which detects 20
acceleration peaks and reconstructs the same endpoint within the test tolerance.

The new native test path is `RecordingReader.read -> PdrReconstructor.reconstruct`,
using that same committed ZIP as a test resource. Three CSV serialization tests,
11 PDR math/filter tests and nine ZIP reader/integration tests all passed.
Reader tests check the detector, explicit acceleration override and automatically
selected acceleration when detector metadata/rows are removed. Each L-route
asserts 20 steps, 14 m, (7,7) endpoint and the exact known step timestamps. Other
tests cover 1 ns interpolation above 2^53, north wraparound, stale/gapped heading,
quaternion/pose errors, no motion, invalid metadata/counts/values, CSV quoting,
and rebuild with a new step length without modifying ZIP bytes. There is no
claim of equality with SciPy for all waveforms (equal-height peak ties may differ).

The live suite has 14 LivePdrTracker tests:
heading change without displacement, before-stop updates, one-ns circular heading
interpolation, delayed detector/event-time association, bounded wait/hold, stale
and invalid heading, detected-versus-plotted counts, immutable snapshots, live
trail memory cap, causal fallback and its startup miss, stationary/gapped input,
synthetic replay and the optional local real-recording replay.
In 0.4.0 the real replay also checks pressure-height agreement and the causal
acceleration diagnostic. Ten RelativeHeightTest cases bring the native total
to 47 (3 serialization + 11 PDR + 9 reader + 14 live + 10 height).

The causal fallback's first synthetic peak is at 1.06 s with rise 0.744726 m/s²,
below the fixed 0.8 threshold. Subsequent confirmed peak timestamps are
1.66, 2.26, ... 12.46 s (19 peaks), whereas the fixture contains 20 ideal steps.
This differs from the 20-step post-stop zero-phase result. The initially
over-optimistic 20-step live test failed; an independent forward-only SciPy
diagnosis confirmed the filter/threshold startup behavior. The test now states
the actual 19-step behavior and first accepted timestamp; **no live threshold or
field data was changed to conceal the miss**. Diagnostic source/output:
`.tooling/inspect_causal_fixture.py`, `.tooling/causal-fixture-diagnostic.json`.

## Supplied real record: one observation, no accuracy score

Raw file: `results/parkback-d75055ef-cf95-47b5-b058-d2458b948921.zip`.
Its unchanged SHA-256 is
`92c0d768a9306c7c1a783cd61d7a1b3843c6895a045ad490bd9639ceb2af5d30`.
Baseline execution was one unchanged reconstruction at 0.7 m, auto Step Detector,
0.5 s heading bound. Later consistency inspection is reported separately below;
no parameter sweep, stride fitting or new field collection was run.
Results, original-stream counts,
sample intervals/accuracy, representative rows and qualitative feedback are in
`results/first-field/README.md`, `data_quality.json` and `baseline/` outputs.
There were no failed/excluded recordings: one supplied, one validated/reconstructed.

The JVM replay sorts stored events by their sensor timestamps, uses those times
as virtual receipt times and compares each integrated point with the unchanged
post-stop Kotlin baseline. It passes for all 107 detector steps within 1e-8 m.
This tests streaming code/timestamp compatibility, **not actual phone callback
latency, live UI performance or physical trajectory accuracy**. Old exports have
no callback receipt timestamps. The actual underlying path length, step count and
endpoint error remain unknown without independent ground truth.

Native Canvas appearance, automatic scrolling, keyboard behavior, UI lifecycle
and perceived reconstruction speed were not observed on a device or emulator.
Their compile/lint checks passed; actual visual/UI acceptance remains manual,
including the new fixed-bottom Stop control and live arrow/diagnostics.

There is no model version, learned estimator or human judge. This is a software
oracle, **not experimental evidence of PDR accuracy**, detector reliability or
garage navigation performance. Raw Android exports still require phone testing.

## 0.4.0 automatic checks on that same supplied ZIP

Question: can stored streams expose disagreement and support relative height
without floor dimensions? This is a software/consistency check, not an accuracy
experiment. One supplied case was attempted and completed, with no exclusions,
parameter search, trained model or independent ground-truth evaluator.

The executed CLI was analysis/check_recording.py on the original ZIP with
output results/first-field/automatic-check/. It calls the existing strict
reader and offline zero-phase acceleration detector (prominence 0.8 m/s²),
synchronizes gyro/RV with a 0.1 s gap bound, and runs analysis/height.py.
Pressure calibration is three continuous seconds, smoothing tau one second,
gap bound two seconds. Native timestamp replay uses the causal acceleration
filter instead; its count is retained as a distinct regime.

| Observation | Result |
|---|---:|
| Hardware detector / offline acceleration / native causal replay | 107 / 115 / 116 |
| RV / gyro predicted net heading change over 66.870 s | -102.646 / -88.912 degrees |
| RV-minus-gyro net difference | -13.734 degrees |
| One-second consistency residual RMS | 0.965 degrees |
| Pressure samples / output height points | 430 / 411 |
| Final relative barometric height | -0.475 m |

Eight extra offline peaks are a disagreement, not measured counting error.
RV fusion uses IMU signals, so gyro/RV consistency is not independent angular
accuracy. The estimated height does not prove actual descent or a floor change.
No true step count, trajectory or height was provided; the report explicitly
sets ground_truth_accuracy=NOT MEASURED.

Artifacts: results/first-field/automatic-check/check_report.json,
height_profile.csv, reverse_height_reference.csv and height_profile.png.
The generated two-panel height PNG was visually inspected; the reversed curve
starts at zero as intended. Original ZIP SHA-256 remains unchanged.
Run log: .tooling/first-field-automatic-check.log. Native replay output is in
LivePdrTrackerTest XML; live and stopped end heights agree within 1e-8 m.

New Python/native tests cover pressure calibration/reset, nanosecond handling,
invalid/absent pressure, rise/descent, no-step vertical motion, independent
baseline offsets, end-zero reversal, discontinuity markers and ambiguous
height ranges. These fixtures validate software behavior only. There is no
physical stair/elevator trial or paired outbound/return recording yet.

## 0.5.0 automatic length and 3D navigation software checks

No new scientific field experiment was run. The evaluator is deterministic
JUnit/pytest assertions using synthetic amplitudes, timestamps and route
geometries, plus the existing unchanged real-recording compatibility test.
There is no ground-truth gait/return accuracy result.

Native totals: 3 CSV + 14 live + 11 PDR + 11 reader + 10 height + 11 navigation
and 8 step-length = 68 tests. Python totals: original 47 + 6 new step-length = 53.
The automatic CLI test calls the real argument parser/output pipeline with
--length-mode auto on a generated SYNTHETIC schema-version-1 ZIP.

Step-length tests cover amplitude response, weak/missing/gapped data fallback,
clipping, known-distance scale calculation, event-time precision above 2^53
and live/saved hardware-step length equality. Existing fixed-mode regression
checks remain unchanged. No thresholds were fit to the user's recording.

Navigation tests cover L-turn directions, remaining distance, pressure-only
elevator paths, walking-step pauses during vertical motion, reversed endpoint
zero, recorded scale preservation, stale inputs, another-level overlaps,
closed loops, off-route unsnapped positions, stationary progress and guarded
near-car messages. Reader integration tests run the shared SYNTHETIC ZIP
through automatic PDR -> reversed 3D route -> navigation; a synthetic pressure
ramp also verifies vertical preservation. This is software correctness only.

The first focused run had 18 tests, one failure: a step exactly at session
start caused reference construction to omit the origin displacement. Keeping
the explicit origin fixed that boundary; the final 68-test run passes.
Log: .tooling/android-navigation-focused.log. Final packaged verification is
.tooling/android-navigation-final.log. No physical data was changed.

No new production dependency, runtime permission, export schema version or
ZIP member was introduced. Source interfaces/settings and phone instructions
are in docs/stride_and_3d_navigation.md.

## Toolchain and reproducibility

Initially Java/Gradle/Android SDK were absent. Portable Temurin JDK 17.0.16,
Android base Platform 35 and Build Tools 35.0.0 were downloaded into ignored
`.tooling/` without OS-wide installation. The project wrapper downloads Gradle
8.9 with its pinned distribution SHA-256. AGP is 8.7.3; Kotlin is 2.0.21.
The debug key and Gradle cache are also under `.tooling/` for this local build.
The mobile change adds only `org.json:json:20240303` as a **test-only** dependency
to exercise metadata parsing on the JVM; Android supplies org.json at runtime.
No new production dependency or runtime permission was added. Version-1 ZIP
members/schema remain unchanged; existing 0.1.0 recordings are readable subject
to the documented mobile preview size limits.

Python environment actually exercised: Python 3.13.5, NumPy 2.3.3, Pandas 2.3.2,
SciPy 1.16.2, Matplotlib 3.10.6, pytest 9.0.3. No new Python dependency installation
was required in this environment.

To use the same portable tools from the repository root in this workspace:

```powershell
$env:JAVA_HOME = (Get-Content .tooling/jdk-path.txt -Raw).Trim()
$env:ANDROID_HOME = (Resolve-Path .tooling/sdk).Path
$env:ANDROID_USER_HOME = Join-Path (Resolve-Path .tooling).Path 'android-home'
$env:GRADLE_USER_HOME = Join-Path (Resolve-Path .tooling).Path 'gradle-home'
cd android
.\gradlew.bat --offline --no-daemon :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
cd ..
```

For normal fresh-machine setup use Android Studio/SDK Manager per README.
To include the local supplied-recording replay in the Android check, add
`'-PfieldRecording=E:\ComputerScience\CODES\CS 6301\results\parkback-d75055ef-cf95-47b5-b058-d2458b948921.zip'`
to that Gradle invocation. Without it, the portable suite skips only that optional
test; the reported final 68-test run **included** it and skipped none. The real
recording is not a test resource and is never packaged into the APK.

The sandbox's default temporary folder was unwritable, so the successful Python
test invocation used these process-local paths (a normal machine can simply run
`python -m pytest -q`):

```powershell
$env:TEMP = (Resolve-Path .tooling/test-temp).Path
$env:TMP = $env:TEMP
$env:MPLCONFIGDIR = (Resolve-Path .tooling/matplotlib).Path
python -m pytest -q
python analysis/reconstruct.py analysis/fixtures/synthetic_l.zip --step-length 0.7 --output results/synthetic
```

Earlier failed attempts are retained: `.tooling/android-build.log` (SDK package
mismatch), `.tooling/android-build-final.log` (one API-27 theme attribute under
minSdk 26), `.tooling/python-tests.log` (temporary-directory errors). The wrong
SDK extension was replaced with the base platform, the unnecessary API-27 style
was removed, and writable temp paths were supplied. A sandbox-only Gradle attempt
also could not connect to its loopback daemon; the final offline build ran with
the required process/network permission. These were corrected before the final
passing outcomes. No SDK license acceptance was automated.
For 0.2.0, the first run compiled the APK but seven reader tests failed because
the fixture was looked up using File's class loader. The test lookup was corrected
to RecordingReaderTest's class loader and all 22 tests passed. The initial log is
`.tooling/android-phone-preview-build.log`; final verification is in the current
Android log above. A final UI adjustment clears stale previews on invalid step
length and hides the keyboard on initial entry; all Android checks passed again.
For 0.3.0 an initial Gradle test-options receiver error was fixed using the explicit
test-task parameter (`.tooling/android-live-build.log`). The first executable
test pass found the causal 19-versus-20 startup mismatch
(`.tooling/android-live-checked.log`); diagnosis and the explicitly corrected test
expectation are described above. The final run passed all 36 tests and lint.

## Remaining physical-phone gate

No emulator/device was available to the agent. The user supplied a successful
0.2.0 export; the agent did not operate that phone. Compile/JVM/lint success does not verify
actual sensor hardware, OEM reporting rates, Activity Recognition grant/denial,
orientation accuracy, screen-lock/Home stop behavior, SAF providers, storage-full
handling, or power/thermal behavior. Complete the phone smoke procedure in
`docs/experiment_plan.md` before the main garage collection. There are no Android
instrumentation test claims. Raw physical accuracy and drift remain unknown.
Also check local post-stop preview, correct start/end and equal metre scales,
step-length/source rebuild, latest-session rebuild after reopening, missing-data
errors and export availability after a preview failure.
For 0.3.0 specifically check updates while walking, heading changes without steps,
stale/invalid heading warnings, detected/plotted/pending/skipped counts and fixed
Stop access. Compare live and stopped outputs as differently labeled estimates.

For 0.4.0 check the three-second pressure zero, height plotting while stationary
or moving vertically, missing/stale pressure warnings, return reference loading
and original-session persistence after reopening. Start return at the actual
outbound endpoint; inspect blue/orange curves, elevator ambiguity and fixed Stop
access. These UI/physical checks remain outstanding.

For 0.5.0 also check the calibration controls/persistence and manual fallback,
live/saved automatic length, actual left/right prompts and 3D view on a phone.
Complete a paired outbound/return including a known vertical segment, without
assuming synthetic or timestamp-replay success implies physical navigation
accuracy. There is no adb/device/emulator execution claim.

## Out of scope

New field experiments, trained ML, drift correction, arbitrary/global relocalization,
automatic floor identification, VLM landmarks, background recording, crash recovery and older-session
browsing were intentionally not implemented. The next approved activity is the
documented phone smoke check and first field collection, not an autonomous
follow-up experiment.
