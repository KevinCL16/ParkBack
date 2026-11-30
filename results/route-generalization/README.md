# Garage return generalization comparison

Each of four linked no-GPS return pairs, including three garage-preset pairs,
was replayed with the same hardware and recovered step timestamps. The fixed
mode uses the step length in each export.
The learned mode runs the existing GPS-trained model in Kotlin on the past
0.8 s of accelerometer data and the previous hardware-step interval. Both
scale modes ran with the ordinary Rotation Vector, relative-turn tracking, and
automatic selection between those heading estimates. The relative methods fall
back to ordinary heading when the pair lacks the necessary recorded stream.

| Heading | Step length | Mean along-route RMS | Mean endpoint gap | Worst endpoint gap | Pairs at or below 5 m |
|---|---|---:|---:|---:|---:|
| Ordinary | Recorded | 3.68 m | 3.18 m | 7.18 m | 3/4 |
| Relative | Recorded | 3.37 m | 3.89 m | 6.21 m | 3/4 |
| **Automatic** | **Recorded** | **3.32 m** | **2.60 m** | **4.85 m** | **4/4** |
| Ordinary | Real-time learned | 3.66 m | 2.88 m | 5.97 m | 3/4 |
| Relative | Real-time learned | 3.34 m | 3.18 m | 5.60 m | 3/4 |
| Automatic | Real-time learned | 3.18 m | 2.79 m | 5.60 m | 3/4 |

The score uses predicted positions at the first time each step is displayed,
compares both versions at the same sample distances, and excludes retrospective
redrawing from the reported along-route score. The choice observes only the
walked prefix and the stored route. It checks every 5 m starting at 15 m, with
two consecutive clear winners required. The last 8 m of the stored route and
any distance after 50 m are outside the selection region. This assessment
compares estimated paths, without independent positions or distances inside
the garage. [Full report](report.json)

On the newest `61bbe2ef` pair, fixed-step relative heading yielded a 6.21 m
endpoint gap. The selector stayed with the compass at the 20 m checkpoint,
yielding 1.05 m. For `edbf8064` it selected relative heading at 30 m; its final
gap stayed at 4.85 m and its chronological along-route error was 2.04 m versus
1.39 m when relative heading was enabled from the start on the same score grid.
The two older linked pairs lacked both heading streams and used the fallback.
Neither step mode switched to relative heading on the two swapped route pairs
where both streams were present. Ten further swapped pairs were fallback-only.
These four linked pairs informed development, with two pairs capable of actively
exercising selection. [Endpoint comparisons](garage-combinations.png)

The default parking preset uses automatic heading selection with recorded step
length. The real-time step model improved average along-route agreement with
that same heading selector, but increased its worst-case final gap. The prior
outdoor GPS holdout also showed higher along-route RMS for the frozen learned
step model. [Outdoor holdout](../live-stride/README.md)

## Reproduce

Run `ReplayAdaptive.java` with the 0.6.16 Android classes, Kotlin standard
library and JSON runtime. Pass the outbound ZIP, return ZIP, and either `fixed`
or the path to `results/final-corpus/model.json`. Append `swapped` for a
deliberately mismatched ZIP pair. Store each trace as
`<saved-return-prefix>-<actual-return-prefix>-<fixed|learned>.tsv`, where each
saved reference is named after its normally linked return. Run
`python -m analysis.evaluate_route_generalization <trace-directory> --output results/route-generalization/report.json`.
