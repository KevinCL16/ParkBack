import edu.utdallas.parkback.ImuSample;
import edu.utdallas.parkback.LivePdrTracker;
import edu.utdallas.parkback.PdrReconstructor;
import edu.utdallas.parkback.PdrRecording;
import edu.utdallas.parkback.RecordingReader;
import edu.utdallas.parkback.ReturnPathAlignment;
import edu.utdallas.parkback.ReturnRoute3D;
import edu.utdallas.parkback.TrajectoryPoint;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Compare raw and visual path endpoints in the production Kotlin replayer. */
class ReplayVisual {
    private record Event(String type, ImuSample sample) {}

    private static void add(List<Event> target, String type, List<ImuSample> source) {
        for (var sample : source) target.add(new Event(type, sample));
    }

    private static void printGap(String mode, PdrRecording back, ReturnRoute3D reference,
                                 List<TrajectoryPoint> raw, ReturnPathAlignment alignment, boolean trace) {
        var visual = alignment.update(raw);
        var a = raw.get(raw.size() - 1);
        var b = visual.get(visual.size() - 1);
        var goal = reference.getNodes().get(reference.getNodes().size() - 1);
        double rawGap = Math.hypot(a.getEastM() - goal.getEastM(), a.getNorthM() - goal.getNorthM());
        double visualGap = Math.hypot(b.getEastM() - goal.getEastM(), b.getNorthM() - goal.getNorthM());
        System.out.printf(Locale.US, "%s\t%s\t%d\t%.9f\t%.9f\t%s%n", mode, back.getSessionId(), raw.size(),
            rawGap, visualGap, alignment.getAdjusted());
        if (trace && mode.equals("live_replay")) {
            for (var node : reference.getNodes()) {
                System.out.printf(Locale.US, "reference\t%.12f\t%.12f%n", node.getEastM(), node.getNorthM());
            }
            for (int i = 0; i < raw.size(); i++) {
                var original = raw.get(i);
                var corrected = visual.get(i);
                System.out.printf(Locale.US, "live_point\t%d\t%.12f\t%.12f\t%.12f\t%.12f%n",
                    original.getTimestampNs(), original.getEastM(), original.getNorthM(),
                    corrected.getEastM(), corrected.getNorthM());
            }
        }
    }

    private static void replayLive(PdrRecording recording, ReturnRoute3D reference, boolean trace, boolean shapeTrace) {
        var tracker = new LivePdrTracker(recording.getStartNs(), recording.getRecordedStepLengthM(),
            recording.getDetectorRegistered(), false, recording.getRecordedLengthConfig(),
            recording.getCalibration(), true, true);
        var alignment = new ReturnPathAlignment(reference);
        var events = new ArrayList<Event>();
        add(events, "accelerometer", recording.getAccelerometer());
        add(events, "rotation_vector", recording.getRotation());
        add(events, "pressure", recording.getPressure());
        for (long time : recording.getSteps()) events.add(new Event("step_detector", new ImuSample(time, new double[]{1}, 3)));
        events.sort(Comparator.comparingLong(event -> event.sample().getTimestampNs()));
        List<TrajectoryPoint> raw = List.of();
        var stepHeights = new ArrayList<Double>();
        int cursor = 0;
        for (long now = recording.getStartNs(); now < recording.getEndNs(); now += 250_000_000L) {
            while (cursor < events.size() && events.get(cursor).sample().getTimestampNs() <= now) {
                var event = events.get(cursor++);
                var sample = event.sample();
                tracker.accept(event.type(), sample.getTimestampNs(), sample.getValues(), sample.getAccuracy(), sample.getTimestampNs());
            }
            var snapshot = tracker.snapshot(now, false);
            raw = snapshot.getResult().getPoints();
            if (shapeTrace) {
                for (int i = stepHeights.size(); i < raw.size(); i++) {
                    var height = snapshot.getHeight();
                    double up = Double.NaN;
                    if (height != null) {
                        long timeNs = raw.get(i).getTimestampNs();
                        for (int j = height.getPoints().size() - 1; j >= 0; j--) {
                            var point = height.getPoints().get(j);
                            if (point.getTimestampNs() <= timeNs) {
                                if (timeNs - point.getTimestampNs() <= 2_000_000_000L && !point.getBreakBefore()) {
                                    up = point.getRelativeM();
                                }
                                break;
                            }
                        }
                    }
                    stepHeights.add(up);
                }
            }
            alignment.update(raw);
        }
        printGap("live_replay", recording, reference, raw, alignment, trace);
        if (shapeTrace) {
            for (var node : reference.getNodes()) {
                System.out.printf(Locale.US, "reference_height\t%s%n", node.getUpM());
            }
            for (var up : stepHeights) {
                System.out.printf(Locale.US, "live_height\t%s%n", up);
            }
        }
    }

    public static void main(String[] args) {
        boolean magneticTrace = args.length > 0 && args[0].equals("--magnetic-trace");
        boolean shapeTrace = args.length > 0 && args[0].equals("--shape-trace");
        boolean trace = magneticTrace || shapeTrace || (args.length > 0 && args[0].equals("--trace"));
        int start = trace ? 1 : 0;
        if (args.length != start + 2) throw new IllegalArgumentException("Expected linked outbound and return ZIPs");
        var out = RecordingReader.INSTANCE.read(new File(args[start]), false, null, null);
        var back = RecordingReader.INSTANCE.read(new File(args[start + 1]), true, null, null);
        if (!out.getSessionId().equals(back.getReturnReferenceSessionId())) throw new IllegalArgumentException("Pair is not linked");
        var ref = ReturnRoute3D.Companion.from(out);
        var raw = PdrReconstructor.INSTANCE.reconstruct(back, back.getRecordedStepLengthM(), false, back.getRecordedLengthConfig());
        printGap("saved_replay", back, ref, raw.getPoints(), new ReturnPathAlignment(ref), false);
        if (magneticTrace) {
            boolean force = out.getRecordedStepSource() != null && out.getRecordedStepSource().startsWith("accelerometer");
            var outbound = PdrReconstructor.INSTANCE.reconstruct(out, out.getRecordedStepLengthM(), force, out.getRecordedLengthConfig());
            for (var point : outbound.getPoints()) {
                System.out.printf(Locale.US, "outbound_point\t%d\t%.12f\t%.12f%n",
                    point.getTimestampNs(), point.getEastM(), point.getNorthM());
            }
        }
        replayLive(back, ref, trace, shapeTrace);
    }
}
