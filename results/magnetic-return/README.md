# Phone-only return matching trial

The baseline is the signed 0.6.11 visual return from chronological APK-class
replays. The candidate also measures the phone's magnetic field as a place
signature. It uses the field components along and across gravity, with gravity
obtained from the latest Rotation Vector. It independently compares the most
recent 24 m with windows on the stored route, allowing five distance ratios from
0.85 to 1.15. It requires correlation of at least 0.88, separation of 0.15 from
alternative locations over 3 m away, field RMS of at most 5 µT and three
consecutive forward matches. Any accepted change is limited to a 7 m horizontal
offset and a 0.35 m update per step. It does not read GPS, labels, camera data,
or the observed endpoint to estimate an offset.

| Linked recordings | Queries | Unique windows / committed | Endpoint disagreement before → after |
|---|---:|---:|---:|
| `385f1fd4` / `0bcad911`, recent GPS-off garage | 36 | 0 / 0 | 4.86 → 4.86 m |
| `77e0f62b` / `f0d6213c`, earlier GPS-off pair | 24 | 0 / 0 | 3.62 → 3.62 m |
| `fab6dbb0` / `8d9d551c`, older development pair | 64 | 0 / 0 | 87.10 → 87.10 m |

Of 124 linked queries, 100 failed the correlation threshold, 22 had too little
field variation, and two had missing feature samples in the window. Six swapped
outbound/return controls received 248 queries and zero commits. All candidates
were rejected for these traces, so the controls do not establish a false-match
rate for a more permissive matcher. Endpoint disagreement is the horizontal
distance to the car position in the saved PDR route; it is not surveyed accuracy.
This is one fixed candidate on three existing linked pairs. Android's regular
navigation was not changed. Synthetic software checks exercise helpful matches,
prefix-only behavior, and weak or missing data. [Detailed results](report.json)

The gravity-based field features follow the convention described by [Tsai and
Manduchi](https://escholarship.org/uc/item/5dj1359d). The matcher and gates in this
prototype are a separate implementation.

## Reproduction

Use the three linked outbound/return ZIP pairs, identified above. Run
`results/step-heading/ReplayVisual.java --magnetic-trace <out.zip> <return.zip>`
as in the [APK replay instructions](../step-heading/README.md) and save the output
to a separate TSV for each return, using its abbreviated ID as the file name.

```powershell
python -m analysis.evaluate_magnetic_return .codex-attachments .tooling/magnetic-return-replay --output results/magnetic-return/report.json
python -m pytest -q analysis/tests/test_magnetic_return.py
```
