# Heading-up replay of the recorded garage climb

The linked `G-out 385f1fd4` and `G-return 0bcad911` sensor archives were replayed
at the app's 250 ms preview interval. The Android reader, PDR, height estimate,
and 3D view were run in a desktop JVM. The view drew to a Java2D implementation
of the Android Canvas calls. The figures therefore show the app's layout and
rendering logic with real recorded inputs. They are desktop renders.

The return pressure height rose from **+2.865 m to +4.478 m** between 83.25 and
88.50 s, while the horizontal estimate covered 6.773 m. The old projection put
the start and end of that segment only **1.624 dp** apart vertically at
330 × 360 dp. Ground-depth motion in one screen direction nearly cancelled
the altitude motion in the other. With the new camera facing the recorded
heading, those same trail points are **39.447 dp** apart vertically in one
frame. The live arrow is held near the lower center while the route moves
around it. The separately calculated recent rise in that frame is 1.353 m,
displayed as **上升 1.4 m**. [Same-frame comparison](garage-heading-up.png)

The release uses live Rotation Vector heading during navigation and
walking direction during history playback. When reviewing a stopped trace,
the overview frames the entire route. The camera and recent-rise label do
not change pressure measurements, PDR positions, or exported recordings.
These results verify the visualization on this recorded route; physical
phone operation and floor accuracy were not tested in this run.
