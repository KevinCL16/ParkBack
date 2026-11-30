# Archived Android return-navigation replay

The signed 0.6.4 and 0.6.9 APKs were replayed on all three field return
recordings that have their linked outbound archives. A fourth recording names
an outbound ZIP absent from the workspace. Both APK-derived JVM runs receive
identical reference-route nodes and identical live inputs at **1,388** 4 Hz
ticks, including east, north, optional barometric height, heading and the
navigation readiness flag. The driver sends no GPS fixes to the navigator.
[APK method and provenance](../apk-baseline-064/README.md)

| Field pair | Matched ticks | Remaining route, 0.6.4 → 0.6.9 | Progress recoveries | Final live IMU gap from stored car | Near-car ticks, 0.6.4 → 0.6.9 |
|---|---:|---:|---:|---:|---:|
| `385f1fd4 / 0bcad911` recent garage test, GPS off | 387 | 34.46 → 2.66 m | 0 → 8 | 6.02 m | 0 → 0 |
| `77e0f62b / f0d6213c` early IMU pair, GPS off | 314 | 56.84 → 3.38 m | 0 → 11 | 6.58 m | 0 → 0 |
| `fab6dbb0 / 8d9d551c` outdoor development pair, GPS in the archives | 687 | 142.69 → 137.07 m | 0 → 3 | 88.32 m | 0 → 0 |

Route-remaining estimates improve after the matcher can resume progress. A
short remaining estimate can still coexist with a substantial position gap,
as in the early IMU pair. The large-error development pair still diverges.
The endpoint column uses the final **live-replay** position and the saved car
node. It can differ from a post-stop reconstruction because the causal tracker
and stop-time processing work differently on early archives.

The recent garage test has a recorded **Mark arrival** at 89.45 s. Each version
emits zero arrival prompts before it and zero through the end of replay. The
two older returns lack that marker. These runs establish absence of emitted
arrival cues in the samples, with no positive field example of a correct cue.
Left/right prompt counts are in the report. Observed turn labels and phone output
latencies are still required to verify the real garage interaction.
[Full trace checks and metrics](report.json)

## Reproduction

Use the APK-derived classes and verified JVM setup from the baseline audit.
Run `results/garage-385f1fd4/Replay.java --audit-inputs <outbound.zip> <return.zip>`
for each version and each pair. Save its UTF-8 standard output beside this file
as `<return-id-prefix>-<apk-version>.tsv`, then run:

```powershell
python results/apk-navigation/audit_navigation.py
```

The check compares all reference nodes, raw reconstruction rows and live
navigation inputs before summarizing. Raw sensor rows, GPS coordinates and
actual parking locations do not appear in these archived program traces.
