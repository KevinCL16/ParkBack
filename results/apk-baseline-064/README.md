# ParkBack 0.6.4 APK baseline audit

The sprint plan pinned 0.6.4. This audit executes the archived APK's own
recording reader and reconstruction classes for the 12 available recordings.
It repeats the same test from the signed 0.6.9 APK and compares both runs to
the ordinary compiled Kotlin classes used for the previous replay.

All three runs have identical timestamps, east/north coordinates and per-step
lengths on **2,717 points across 12 recordings**. The replay prints the exact
Java hexadecimal representation of each double, with no decimal rounding.
The three lossless trace SHA-256 values match. Each recording uses its saved
step length and recorded settings, with the standard Rotation Vector heading.

The matched Kotlin baseline and the 0.6.4 APK replay yield identical O1/O2
heading scores. The O2 scoring window, 162 GPS reference points, and all
eight 20-second direction windows are shared between the baseline and the
frozen gyroscope-first candidate:

| O2 held-out measure | 0.6.4 APK baseline | Gyroscope-first candidate |
|---|---:|---:|
| Time-matched GPS path RMSE | 4.5972 m | 4.6543 m |
| Median absolute direction error | 5.72° | 5.40° |
| IMU start-to-end gap | 4.91 m | 4.36 m |
| Last scored GPS residual | 3.48 m | 4.34 m |

RMSE rose about 1.24%, and the median absolute bearing error fell about
0.32°, below the planned 5° alternative threshold. The navigation release
continues to use its original heading. This audit validates the scoring
baseline on the available field recordings. The returned GPS errors remain
outdoor reference agreement. [Replay proof and hashes](report.json) · [Rerun scores](heading-score/report.json)

The same scoring windows also give the relative displacement errors below.
Vector RMSE uses the difference between GPS and IMU displacement vectors from
the same two fixes. Chord length MAE uses the absolute difference in length.

| Route | Matched 20 s windows | Vector RMSE, baseline → candidate | Chord length MAE, baseline → candidate |
|---|---:|---:|---:|
| O1 development | 10 | 5.836 → 5.822 m | 3.503 → 3.501 m |
| O2 holdout | 8 | 3.209 → 3.161 m | 1.119 → 1.168 m |

The optional `--displacement-report` output records every matched interval and
uses the frozen windows and heading settings. [Displacement results](heading-score/relative_displacement.json)

## Reproduction

The two APKs passed `apksigner verify` and share the existing ParkBack signing
certificate. Their app code is in `classes3.dex`. Translate that entry into a
temporary class directory with [dex2jar v2.4](https://github.com/pxb1988/dex2jar/releases/tag/v2.4)
and `TranslateDex.java`. `AddStackMaps.java` uses the bundled ASM 9.5 to rederive
the JVM verifier frames. Run the same `Replay.java --lossless` over the 12
original ZIPs **in the same order** with Java 17 `-Xverify:all`, the chosen app
classes, Kotlin standard library 2.0.21 and JSON 20240303 on the class path.
These are JVM executions of the APK-derived PDR classes, and physical phone
behavior, timestamp delivery and GPS-off return guidance still need field checks.

Place the resulting lossless traces at `.tooling/apk-baseline-064/exact-0.6.4.tsv`,
`exact-0.6.9.tsv` and `exact-jvm.tsv`. Run `Replay.java` without `--lossless` for
the decimal TSV used by the existing heading evaluator. Substitute the actual
O1 and O2 export paths in the command:

```powershell
python results/heading-067/evaluate_heading.py O1.zip O2.zip --baseline .tooling/apk-baseline-064/replay-0.6.4.tsv --output results/apk-baseline-064/heading-score
python results/apk-baseline-064/verify.py
```
