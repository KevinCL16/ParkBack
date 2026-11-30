import edu.utdallas.parkback.*;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Runs both app heading paths and the live selector against an original export pair. */
class ReplayAdaptive {
    private record Event(String kind, ImuSample sample) {}
    private static void add(List<Event> events, String kind, List<ImuSample> samples) {
        for (var sample : samples) events.add(new Event(kind, sample));
    }

    private static void printRoute(String mode, ReturnRoute3D route) {
        for (var node : route.getNodes()) {
            System.out.printf(Locale.US, "reference\t%s\t%.12f\t%.12f%n", mode, node.getEastM(), node.getNorthM());
        }
    }

    public static void main(String[] args) throws Exception {
        var model = args[2].equals("fixed") ? null : LearnedStepModel.Companion.fromJson(Files.readString(Path.of(args[2])));
        boolean swapped = args.length > 3 && args[3].equals("swapped");
        var out = RecordingReader.INSTANCE.read(new File(args[0]), model != null, null, null);
        var back = RecordingReader.INSTANCE.read(new File(args[1]), true, null, null);
        if (out.getSessionId().equals(back.getReturnReferenceSessionId()) == swapped) throw new IllegalArgumentException("Invalid pair role");
        var tracker = GarageReturnTracking.Companion.from(out, model);
        var compassRoute = tracker.getRoute();
        var relativeRoute = tracker.getRelativeRoute();
        boolean both = relativeRoute != null && !back.getGameRotation().isEmpty();
        var compassView = new ReturnPathAlignment(compassRoute);
        var relativeView = new ReturnPathAlignment(both ? relativeRoute : compassRoute);
        printRoute("compass", compassRoute);
        printRoute("relative", both ? relativeRoute : compassRoute);

        var live = new LivePdrTracker(back.getStartNs(), back.getRecordedStepLengthM(), back.getDetectorRegistered(),
            false, back.getRecordedLengthConfig(), back.getCalibration(), true, true, both, model);
        var events = new ArrayList<Event>();
        add(events, "accelerometer", back.getAccelerometer());
        add(events, "rotation_vector", back.getRotation());
        add(events, "pressure", back.getPressure());
        if (both) add(events, "game_rotation_vector", back.getGameRotation());
        for (long t : back.getSteps()) add(events, "step_detector", List.of(new ImuSample(t, new double[]{1.0}, 3)));
        events.sort(Comparator.comparingLong(e -> e.sample().getTimestampNs()));
        int cursor = 0, emitted = 0;
        boolean choseRelative = false;
        for (long now = back.getStartNs(); now <= back.getEndNs(); now += 250_000_000L) {
            while (cursor < events.size() && events.get(cursor).sample().getTimestampNs() <= now) {
                var e = events.get(cursor++);
                var sample = e.sample();
                live.accept(e.kind(), sample.getTimestampNs(), sample.getValues(), sample.getAccuracy(), sample.getTimestampNs());
            }
            var snapshot = live.snapshot(now, false);
            var relative = snapshot.getResult().getPoints();
            var compass = both ? snapshot.getCompassPoints() : relative;
            var height = snapshot.getHeight();
            var frame = tracker.update(compass, both ? relative : null, height);
            choseRelative = frame.getUsesRelative();
            var fixedCompass = compassView.update(compass, height);
            var fixedRelative = relativeView.update(relative, height);
            while (emitted < compass.size()) {
                int i = emitted++;
                var raw = compass.get(i);
                var a = fixedCompass.get(i);
                var b = fixedRelative.get(i);
                var current = frame.getPoints().get(i);
                System.out.printf(Locale.US,
                    "point\t%d\t%.12f\t%.12f\t%.12f\t%.12f\t%.12f\t%.12f\t%.12f\t%.12f\t%s%n",
                    raw.getTimestampNs(), raw.getEastM(), raw.getNorthM(), a.getEastM(), a.getNorthM(), b.getEastM(),
                    b.getNorthM(), current.getEastM(), current.getNorthM(), choseRelative);
            }
        }
        System.out.printf(Locale.US, "decision\t%s\t%s\t%s%n", both, choseRelative, tracker.getDecisionM());
    }
}
