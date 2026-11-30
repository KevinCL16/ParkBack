# ParkBack 0.6.2 GPS step-length replay

The Android GPS calibration code replayed both unmodified ZIPs from the same
linked development walk. It used 20-second GPS windows with horizontal accuracy
of at most 8 m and matched the recorded hardware step events on the monotonic
clock. For each recording, the returned value is the sum of accepted window
displacements divided by the number of hardware steps in those windows.

| Metric | Outbound `fab6dbb0` | Return `8d9d551c` |
|---|---:|---:|
| First reported GPS fix after Start | 0.73 s (±8.54 m) | 1.03 s (±6.37 m) |
| First GPS fix passing the app's 8 m gate | 2.40 s | 1.03 s |
| First recorded hardware step after Start | 12.86 s | 11.66 s |
| Fixes with ≤8 m reported horizontal accuracy and no mock flag | 163 / 164 | 171 / 171 |
| Accepted windows | 7 | 6 |
| Summed GPS displacement in those windows | 180.472 m | 150.690 m |
| Matched hardware steps / recorded hardware steps | 264 / 276 | 222 / 289 |
| GPS estimate | 0.6836 m/step | 0.6788 m/step |
| Original uncalibrated IMU amplitude estimate | 0.610 m/step | 0.607 m/step |

The GPS estimates differ by 0.0048 m/step on these linked recordings. The
walk served as development input. Actual step length and navigation accuracy
still require independent validation. The earlier
[paired diagnosis](../paired-fab6dbb0-8d9d551c/README.md) found an outbound
net heading difference of about 36° relative to GPS.

To rerun, set `PARKBACK_GPS_DEVELOPMENT_ZIPS` to the absolute paths of the two
locally available ZIPs joined by the OS path separator. From `android/`, run

```powershell
.\gradlew.bat --offline :app:testDebugUnitTest --tests '*GpsStepCalibrationTest'
```

The JUnit report
`app/build/test-results/testDebugUnitTest/TEST-edu.utdallas.parkback.GpsStepCalibrationTest.xml`
contains the per-window times, distances and step counts. These outputs contain
no GPS coordinates.
