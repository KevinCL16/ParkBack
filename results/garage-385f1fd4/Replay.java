import edu.utdallas.parkback.ImuSample;
import edu.utdallas.parkback.LivePdrTracker;
import edu.utdallas.parkback.PdrReconstructor;
import edu.utdallas.parkback.PdrRecording;
import edu.utdallas.parkback.RecordingReader;
import edu.utdallas.parkback.ReturnNavigator;
import edu.utdallas.parkback.ReturnRoute3D;
import edu.utdallas.parkback.RouteNode;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Runs the current production reconstruction and return navigator on the supplied garage pair. */
class Replay {
    private record Event(String type, ImuSample sample) {}

    private static void add(List<Event> events, String type, List<ImuSample> samples) {
        for (var sample : samples) events.add(new Event(type, sample));
    }

    private static void path(String label, PdrRecording recording) {
        var result = PdrReconstructor.INSTANCE.reconstruct(
            recording, recording.getRecordedStepLengthM(), false, recording.getRecordedLengthConfig());
        var height = result.getHeight();
        System.out.printf(Locale.US, "PATH\t%s\t%d\t%d\t%.9f\t%s\n", label, result.getStepCount(),
            recording.getSteps().size(), result.getDistanceM(), height.getCurrentM());
        for (var point : result.getPoints()) {
            System.out.printf(Locale.US, "POINT\t%s\t%d\t%.9f\t%.9f\n", label,
                point.getTimestampNs() - recording.getStartNs(), point.getEastM(), point.getNorthM());
        }
    }

    private static void navigation(PdrRecording recording, ReturnRoute3D reference, boolean audit) {
        var tracker = new LivePdrTracker(recording.getStartNs(), recording.getRecordedStepLengthM(),
            recording.getDetectorRegistered(), false, recording.getRecordedLengthConfig(),
            recording.getCalibration(), true, true);
        var navigator = new ReturnNavigator(reference);
        var events = new ArrayList<Event>();
        add(events, "accelerometer", recording.getAccelerometer());
        add(events, "rotation_vector", recording.getRotation());
        add(events, "pressure", recording.getPressure());
        for (long time : recording.getSteps()) events.add(new Event("step_detector", new ImuSample(time, new double[]{1}, 3)));
        events.sort(Comparator.comparingLong(event -> event.sample().getTimestampNs()));
        System.out.printf(Locale.US, "REFERENCE\t%s\t%.9f\n", reference.getHasHeight(), reference.getLengthM());
        if (audit) {
            for (var node : reference.getNodes()) {
                System.out.printf(Locale.US, "NODE\t%a\t%a\t%a%n", node.getEastM(), node.getNorthM(), node.getUpM());
            }
        }
        int cursor = 0;
        // Android stores event times, so this deterministic 4 Hz replay uses them in place of callback times.
        for (long now = recording.getStartNs(); now < recording.getEndNs(); now += 250_000_000L) {
            while (cursor < events.size() && events.get(cursor).sample().getTimestampNs() <= now) {
                var event = events.get(cursor++);
                var s = event.sample();
                tracker.accept(event.type(), s.getTimestampNs(), s.getValues(), s.getAccuracy(), s.getTimestampNs());
            }
            var snapshot = tracker.snapshot(now, false);
            var points = snapshot.getResult().getPoints();
            var end = points.get(points.size() - 1);
            var h = snapshot.getHeight();
            Double height = h != null && h.getSampleAgeS() != null && h.getSampleAgeS() <= 2
                && h.getPoints().stream().noneMatch(point -> point.getBreakBefore()) ? h.getCurrentM() : null;
            var position = new RouteNode(end.getEastM(), end.getNorthM(), reference.getHasHeight() ? height : null);
            Integer accuracy = snapshot.getHeadingAccuracy();
            boolean usable = snapshot.getHeadingDeg() != null && snapshot.getSkippedSteps() == 0
                && accuracy != null && accuracy > 0;
            if (audit) {
                System.out.printf(Locale.US, "STATE\t%d\t%a\t%a\t%a\t%a\t%s%n", now - recording.getStartNs(),
                    position.getEastM(), position.getNorthM(), position.getUpM(), snapshot.getHeadingDeg(), usable);
            }
            var update = navigator.update(position, snapshot.getHeadingDeg(), usable);
            System.out.printf(Locale.US, "NAV\t%d\t%d\t%d\t%.9f\t%.9f\t%.9f\t%s\t%s\n",
                now - recording.getStartNs(), snapshot.getResult().getStepCount(), snapshot.getSkippedSteps(),
                update.getProgressM(), update.getRemainingM(), update.getCrossTrackM(), update.getNearCar(),
                update.getStatus());
        }
    }

    public static void main(String[] args) {
        boolean audit = args.length > 0 && args[0].equals("--audit-inputs");
        int input = audit ? 1 : 0;
        if (args.length != input + 2) throw new IllegalArgumentException("Expected an outbound and linked return ZIP.");
        var out = RecordingReader.INSTANCE.read(new File(args[input]), false, null, null);
        var back = RecordingReader.INSTANCE.read(new File(args[input + 1]), true, null, null);
        if (!out.getSessionId().equals(back.getReturnReferenceSessionId())
                || out.getRecordedStepLengthM() != back.getRecordedStepLengthM()) {
            throw new IllegalArgumentException("Expected the linked outbound with the same recorded step length.");
        }
        path("out", out);
        path("return", back);
        navigation(back, ReturnRoute3D.Companion.from(out), audit);
    }
}
