import edu.utdallas.parkback.ImuSample;
import edu.utdallas.parkback.LivePdrTracker;
import edu.utdallas.parkback.PdrReconstructor;
import edu.utdallas.parkback.RecordingReader;
import edu.utdallas.parkback.TrajectoryPoint;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Replays the existing 0.6.3 Kotlin classes without changing the app or its tests. */
public class Replay {
    record Event(String type, ImuSample sample) {}

    private static void add(List<Event> events, String type, List<ImuSample> samples) {
        for (var sample : samples) events.add(new Event(type, sample));
    }

    public static void main(String[] args) {
        var file = new File(args[0]);
        for (boolean recover : new boolean[] {false, true}) {
            // Retain acceleration for live replay even when the recorded step length is fixed.
            var recording = RecordingReader.INSTANCE.read(file, true, recover);
            if (!recording.getDetectorRegistered()) throw new IllegalStateException("Expected hardware steps");
            double length = recording.getRecordedStepLengthM();
            var config = recording.getRecordedLengthConfig();
            var saved = PdrReconstructor.INSTANCE.reconstruct(recording, length, false, config);
            var tracker = new LivePdrTracker(recording.getStartNs(), length, true, false, config,
                recording.getCalibration(), recover);
            var events = new ArrayList<Event>();
            add(events, "accelerometer", recording.getAccelerometer());
            add(events, "rotation_vector", recording.getRotation());
            add(events, "pressure", recording.getPressure());
            for (long time : recording.getSteps()) {
                events.add(new Event("step_detector", new ImuSample(time, new double[] {1}, 3)));
            }
            events.sort(Comparator.comparingLong(event -> event.sample().getTimestampNs()));
            for (var event : events) {
                var sample = event.sample();
                long time = sample.getTimestampNs();
                // ZIPs preserve event time. Use it as callback time for this deterministic replay.
                tracker.accept(event.type(), time, sample.getValues(), sample.getAccuracy(), time);
            }
            var live = tracker.snapshot(recording.getEndNs(), true);
            var points = saved.getPoints();
            var livePoints = live.getResult().getPoints();
            boolean same = points.size() == livePoints.size();
            for (int i = 0; same && i < points.size(); i++) {
                TrajectoryPoint a = points.get(i), b = livePoints.get(i);
                same = a.getTimestampNs() == b.getTimestampNs()
                    && Math.hypot(a.getEastM() - b.getEastM(), a.getNorthM() - b.getNorthM()) < 1e-7;
            }
            String arm = recover ? "startup" : "original";
            System.out.printf(Locale.US, "LOOP_ARM %s %d %.12f %d %d %d %s%n", arm, saved.getStepCount(),
                saved.getDistanceM(), recording.getSteps().size(), live.getRecoveredStartupSteps(),
                live.getSkippedSteps(), same);
            for (var point : points) {
                System.out.printf(Locale.US, "LOOP_POINT %s %d %.12f %.12f%n", arm,
                    point.getTimestampNs() - recording.getStartNs(), point.getEastM(), point.getNorthM());
            }
        }
    }
}
