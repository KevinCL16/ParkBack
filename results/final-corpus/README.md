# Final field evaluation · ParkBack 0.6.8

The corpus contains 12 actual recordings from one Samsung SM-S936U, with 655,995
sensor and annotation rows, 2,678 hardware step events, and 27.6 minutes of
recording. Six walks have 1,069 GPS fixes in total. Six do not contain GPS. Each
recording was reconstructed with the Android Kotlin pipeline and its recorded
settings. [The field index](report.json) contains counts and replay diagnostics by
session, including step sources, GPS availability, heights and route links.

The linked no-GPS pair from the latest garage test has a 6.02 m horizontal
endpoint disagreement and a 0.22 m barometric-height closure residual. An older
IMU pair has a 10.70 m horizontal residual, and an older GPS-development pair
has an 89.92 m residual. One older return, `67bd8d26`, names an outbound session
that was absent from the local archive. It contributes to sensor and trajectory
diagnostics. For garage progress, see the [matched replay](../return-recovery-067/README.md).

## Learned step length

The [training script](../../analysis/final_corpus.py) fits ridge regression on
GPS chord distance per hardware step. It takes cadence and accelerometer
amplitude as inputs. Five GPS recordings contribute 32 development windows in
four route groups. The linked GPS pair shares a group. The model reports
leave-one-route-out results on development data and scores the separate O2 walk
after fitting. It uses no indoor geometry or GPS in inference. [Model](model.json)
and [window measurements](reference_windows.json) accompany the source.

| O2 holdout measure | O1-calibrated fixed length | Supervised model |
|---|---:|---:|
| Window distance MAE over five GPS windows | 0.80 m | 1.13 m |
| Time-matched path RMSE over 162 GPS fixes | 4.60 m | 5.48 m |
| GPS residual at the last scored fix | 3.48 m | 1.70 m |
| Estimated IMU start-to-end gap | 4.91 m | 3.41 m |

The pooled training-only fixed baseline has a 1.47 m O2 window MAE. The
O1-calibrated fixed length has the lowest O2 path and window errors and stays in
the released navigation presets. The alternate heading result is documented in
the [heading experiment](../heading-067/README.md). The trained model ships as a
saved-walk comparison. The [O2 plot](o2_overlay.png) uses local axes. The
[JVM verification](android-ml-verification.json) matches every one of the 314
Python timestamps and coordinates, with a maximum point difference below 1e-8 m.

## Reproduction

Finish the Android build before creating a fresh Android baseline. Use
`results/heading-067/Replay.java` with the Android Kotlin runtime classes,
`kotlin-stdlib-2.0.21.jar` and `json-20240303.jar`. Replay the original ZIPs or use
the bundled `android.tsv` to reuse the frozen reconstruction. With the field
archives available locally, pass the 12 files to the evaluation script. Example
in PowerShell from the repository root, with the field ZIPs in `field-recordings`:

```powershell
$fieldZips = @(Get-ChildItem field-recordings -File -Filter '*.zip' | ForEach-Object FullName)
python -m analysis.final_corpus @fieldZips --android-baseline results/final-corpus/android.tsv --output results/replay-final
```

The submission includes derived trajectories in local coordinates, aggregate
diagnostics and the labeled software fixture. Original ZIPs with precise field
locations are kept in the original workspace. Without them, the submitted
synthetic fixture exercises the normal reconstruction command and the stored
derived files show the real field results.
