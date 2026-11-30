# Automatic direction and relative-height matching

The 0.6.12 candidate compares the most recent 24 m of walking with several
nearby portions of the reversed saved route. It compares changes in direction
and elevation, allowing the two distance estimates to differ. It requires two
consecutive forward matches and rejects an ambiguous location, weak or missing
height, and horizontal offsets over 7 m. It blends any confirmed horizontal
offset into later displayed positions. It does not edit the raw reconstruction,
correct the barometer reading, use GPS or manual markers, or force the cursor to
the car at the end of the walk. The visual interface uses the same controls.

| Chronological recording replay | Along-route RMS disagreement | End-of-walk disagreement | Scored distance samples |
|---|---:|---:|---:|
| `0bcad911`, recent GPS-off garage | 3.77 → 3.51 m | 4.86 → 2.11 m | 94 |
| `f0d6213c`, earlier GPS-off pair | 5.13 → 5.13 m | 3.62 → 2.39 m | 69 |
| `8d9d551c`, older development pair, GPS excluded | 40.45 → 40.06 m | 87.10 → 86.58 m | 159 |

For each version, the along-route score compares horizontal positions every
metre on the same baseline distance grid, starting at 10 m and ending at the
shorter of the saved and live paths. The recent garage replay improved at 11/94
samples and worsened at 0/94, using a 5 cm threshold for a changed score. The
earlier GPS-off replay first adjusted at 78.88 m, after the last common-distance
sample, and improved the endpoint only. All six swapped-reference controls
retained the 0.6.11 display positions in the replay. The older severe-error
case remains unresolved. The scores measure agreement with an estimated saved
route; the archives do not provide surveyed coordinates or independent matched
landmarks for the garage. [Garage overlay](garage-comparison.png) · [Detailed results](report.json)

The signed APK was built and verified with the 0.6.11 signing certificate. The
results above were reproduced with the matcher extracted from the signed APK,
and the display integration agreed point by point on the three linked traces.
The Android JVM suite passed 90 tests and skipped four optional field replays;
lint reported zero errors and 50 warnings. All 82 Python tests passed. This APK
was not run on a physical phone in this session.

## Reproduction

Run `../step-heading/ReplayVisual.java --shape-trace <out.zip> <return.zip>`
against the APK-derived 0.6.11 classes and save one TSV per return named after
its abbreviated ID in the table. `ReplayShape.java <saved.tsv> <walked.tsv>`
runs the Kotlin matcher with each trace in chronological order. Run it once
for each of the nine ordered choices of saved and walked trace, writing
`<saved-id>-<walked-id>.tsv` in the same directory. Score with
`python -m analysis.evaluate_shape_return <trace-directory> --output results/shape-return/report.json`.
