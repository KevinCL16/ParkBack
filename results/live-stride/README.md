# Live step-length and heading investigation

The linked `G-out fc15f9fd` / `G-return edbf8064` archives both contain Rotation
Vector, Game Rotation Vector, accelerometer, hardware steps and pressure. Neither
contains GPS. The app's retained raw timestamps are used for every comparison.
The latest return had 139 hardware events, seven recovered startup steps and no
skipped steps in the Android live replay. The recorded step length is 0.741 m.

| Latest garage pair | Along-route horizontal RMS difference | Final horizontal gap |
|---|---:|---:|
| 0.6.14 | 3.95 m | 7.18 m |
| Frozen GPS-trained step length only | 3.47 m | 5.97 m |
| 0.6.15 with relative heading and recorded step length | **1.60 m** | **4.85 m** |
| 0.6.15 with the GPS-trained step model also enabled for the replay | 1.34 m | 5.60 m |

The RMS uses the same 91 equal-distance samples tied to the original step
sequence. Endpoints and the reference route are both inertial estimates. The
0.6.15 result exactly reproduced the separate yaw-only replay. Older pairs
`0bcad911` and `f0d6213c` lack Game Rotation Vector and retain their 2.11 and
2.39 m terminal gaps. The latest garage recording is the sole complete pair
with both heading streams. The ground-truth position inside the garage remains
unknown. [Overlay](garage-heading.png) · [All comparison metrics](report.json)

After three stable hardware step intervals, the garage tracker aligns the two
heading streams at that moment. Subsequent steps use the game vector's relative
turns. The starting orientation still comes from Rotation Vector. The tracker
falls back if the two required readings are unavailable or disagree excessively.
The 95th-percentile difference in the subsequent heading change was 7.09° over
129 outbound steps and 20.19° over 136 return steps. This is inter-sensor
disagreement. [Sensor diagnostics](sensors.json)

The GPS model was previously fitted to 32 near-straight outdoor windows in four
development route groups using recent cadence and accelerometer amplitude. The
live Kotlin tracker now supports the same model and looks back 0.8 s at each
hardware step. There are no GPS reads during inference. On the separate outdoor
O2 holdout (162 GPS fixes and five step-distance windows), the frozen model
improves the last GPS residual (3.48 → 1.70 m) while increasing whole-route RMS
(4.60 → 5.48 m) and the step-distance window MAE (0.80 → 1.13 m). The milder
personalized update gives 4.42 m GPS RMS and 1.01 m window MAE, and also worsens
along-route agreement in two garage pairs. For these tradeoffs, the APK keeps
its recorded step-length setting. The live learned model is exercised through
the controlled replay rather than the ordinary parking preset.

## Reproduce

Run `ReplayStride.java` with the 0.6.14 app classes, Kotlin standard library and
JSON runtime against each linked outbound/return ZIP pair. Save each result as
`<return-prefix>.tsv`. Run `python -m analysis.evaluate_live_stride setup
<archives> <traces> --output results/live-stride/sensors.json` to create the
per-step inputs. Pass a third argument `<return-prefix>-<mode>-input.tsv` to the
same Java replay, and save stdout as `<return-prefix>-<mode>.tsv`. Use
`--production` with 0.6.15 app classes for the shipped algorithm; append
`results/final-corpus/model.json` for the live learned-model comparison.
Run `python -m analysis.evaluate_live_stride score <archives> <traces>
--output results/live-stride/report.json` to score the results.
