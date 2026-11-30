# Distance calibration from the saved 3D route

This is a follow-up to the shipped 0.6.11 visual return. The baseline applies
the existing bounded directional correction. The candidate uses the shapes of
stored and observed **horizontal** paths to identify bends, and applies a
bounded stride multiplier to future steps only after three unambiguous
ordered correspondences give two consistent interval-length ratios. Each
bend requires 5 m of subsequent observed movement to confirm. The saved
route is known before the return starts. No endpoint or GPS fix is used to
choose the multiplier.

The three field traces below came from the signed 0.6.11 APK's own
reconstruction and alignment classes. `ReplayVisual.java --trace` uses the
same chronological software replay and exports the reference, raw positions
and displayed positions.

| Field replay | Unique bend correspondences | Steps with a new distance scale | 0.6.11 endpoint gap | Endpoint gap if a person had confirmed that bend as the same landmark |
|---|---:|---:|---:|---:|
| `0bcad911`, recent GPS-off garage | 1 | 0 | 4.86 m | 0.88 m |
| `f0d6213c`, earlier GPS-off pair | 1 | 0 | 3.62 m | 3.56 m |
| `8d9d551c`, older outdoor development pair | 1 | 0 | 87.10 m | 89.25 m |

There was insufficient geometry to apply an automatic distance correction on
any field recording. The last column is a **conditional calculation**, not a
field test: it translates the remaining estimate using one presumed common
physical point. These archives lack an independent mark at the selected bend.
The successful recent case uses a bend nearer the car, after approximately
76.5 m of estimated return travel. The early or questionable matches give
little improvement or worsen the endpoint. Use an actual shared landmark to
test whether this is useful in a garage. [Per-pair details](report.json)

```powershell
python -m analysis.evaluate_route_scale results/route-scale/0bcad911.tsv results/route-scale/f0d6213c.tsv results/route-scale/8d9d551c.tsv --output results/route-scale/report.json
```
