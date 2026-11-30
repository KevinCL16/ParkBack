import edu.utdallas.parkback.*;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.HashMap;
import java.util.Map;

/** Produce the unchanged app reference and chronological live path for a linked pair. */
class ReplayStride {
    private record Event(String kind, ImuSample sample) {}
    private record Change(double length, double degrees) {}

    private static Map<Long, Change> changes(Path file, String side) throws Exception {
        var result = new HashMap<Long, Change>();
        try (var lines = Files.lines(file)) {
            for (var row : lines.map(line -> line.split("\t")).filter(fields -> fields[0].equals(side)).toList()) {
                result.put(Long.parseLong(row[1]), new Change(Double.parseDouble(row[2]), Double.parseDouble(row[3])));
            }
        }
        return result;
    }

    private static void apply(List<TrajectoryPoint> points, Map<Long, Change> changes, List<TrajectoryPoint> adjusted) {
        if (adjusted.isEmpty()) adjusted.add(points.get(0));
        for (int i = adjusted.size(); i < points.size(); i++) {
            var a = points.get(i-1);
            var b = points.get(i);
            double e = b.getEastM() - a.getEastM(), n = b.getNorthM() - a.getNorthM();
            var change = changes.get(b.getTimestampNs());
            if (change != null) {
                double angle = Math.toRadians(change.degrees());
                double factor = Double.isFinite(change.length()) ? change.length() / Math.hypot(e,n) : 1.;
                double rotated = e*Math.cos(angle) + n*Math.sin(angle);
                n = factor * (n*Math.cos(angle) - e*Math.sin(angle));
                e = factor * rotated;
            }
            var last = adjusted.get(i-1);
            adjusted.add(new TrajectoryPoint(b.getTimestampNs(), last.getEastM()+e, last.getNorthM()+n));
        }
    }

    private static ReturnRoute3D reverse(PdrRecording recording, PdrResult original, List<TrajectoryPoint> points) {
        var rebuilt = original.copy(points, original.getStepSource(), original.getStepLengthM(), original.getWarnings(),
            original.getSynthetic(), original.getHeight(), original.getStepLengthsM(), original.getHeadingCalibrated());
        var recorded = ReturnRoute3D.Companion.recorded(recording, rebuilt, recording.getSteps());
        var nodes = recorded.getNodes();
        var exit = nodes.get(nodes.size()-1);
        var result = new ArrayList<RouteNode>();
        for (int i = nodes.size()-1; i >= 0; --i) {
            var p = nodes.get(i);
            result.add(new RouteNode(p.getEastM()-exit.getEastM(), p.getNorthM()-exit.getNorthM(),
                p.getUpM() == null ? null : p.getUpM()-exit.getUpM()));
        }
        return new ReturnRoute3D(recording.getSessionId(), result, recorded.getWarnings());
    }

    private static void add(List<Event> events, String kind, List<ImuSample> samples) {
        for (var sample : samples) events.add(new Event(kind, sample));
    }

    public static void main(String[] args) throws Exception {
        var out = RecordingReader.INSTANCE.read(new File(args[0]), args.length > 3, null, null);
        var back = RecordingReader.INSTANCE.read(new File(args[1]), true, null, null);
        if (!out.getSessionId().equals(back.getReturnReferenceSessionId())) throw new IllegalArgumentException("Pair mismatch");
        boolean production = args.length > 2 && args[2].equals("--production");
        var learned = production && args.length > 3 ? LearnedStepModel.Companion.fromJson(Files.readString(Path.of(args[3]))) : null;
        var route = ReturnRoute3D.Companion.from(out);
        var outbound = PdrReconstructor.INSTANCE.reconstruct(out, out.getRecordedStepLengthM(), false,
            out.getRecordedLengthConfig(), learned);
        var adjustedOutbound = new ArrayList<>(outbound.getPoints());
        var backChanges = Map.<Long, Change>of();
        if (learned != null) {
            route = reverse(out, outbound, adjustedOutbound);
        } else if (args.length > 2 && !production) {
            adjustedOutbound.clear();
            apply(outbound.getPoints(), changes(Path.of(args[2]), "out"), adjustedOutbound);
            route = reverse(out, outbound, adjustedOutbound);
            backChanges = changes(Path.of(args[2]), "back");
        }
        for (var point : adjustedOutbound) {
            System.out.printf(Locale.US, "out\t%d\t%.12f\t%.12f%n", point.getTimestampNs(), point.getEastM(), point.getNorthM());
        }
        for (var node : route.getNodes()) {
            System.out.printf(Locale.US, "reference\t%.12f\t%.12f\t%s%n", node.getEastM(), node.getNorthM(), node.getUpM());
        }
        var view = new ReturnPathAlignment(route);
        var live = production ? LivePdrTracker.class.getConstructor(long.class, double.class, boolean.class, boolean.class,
            StepLengthConfig.class, ImuCalibration.class, boolean.class, boolean.class, boolean.class, LearnedStepModel.class)
            .newInstance(back.getStartNs(), back.getRecordedStepLengthM(), back.getDetectorRegistered(), false,
                back.getRecordedLengthConfig(), back.getCalibration(), true, true, true, learned)
            : new LivePdrTracker(back.getStartNs(), back.getRecordedStepLengthM(), back.getDetectorRegistered(),
                false, back.getRecordedLengthConfig(), back.getCalibration(), true, true);
        var events = new ArrayList<Event>();
        add(events, "accelerometer", back.getAccelerometer());
        add(events, "rotation_vector", back.getRotation());
        if (production) {
            var game = (List<?>) PdrRecording.class.getMethod("getGameRotation").invoke(back);
            for (var sample : game) events.add(new Event("game_rotation_vector", (ImuSample) sample));
        }
        add(events, "pressure", back.getPressure());
        for (long t : back.getSteps()) add(events, "step_detector", List.of(new ImuSample(t, new double[]{1}, 3)));
        events.sort(Comparator.comparingLong(event -> event.sample().getTimestampNs()));
        int cursor = 0;
        int emitted = 0;
        var adjustedRaw = new ArrayList<TrajectoryPoint>();
        LivePdrSnapshot snapshot = null;
        for (long now = back.getStartNs(); now <= back.getEndNs(); now += 250_000_000L) {
            while (cursor < events.size() && events.get(cursor).sample().getTimestampNs() <= now) {
                var event = events.get(cursor++);
                var s = event.sample();
                live.accept(event.kind(), s.getTimestampNs(), s.getValues(), s.getAccuracy(), s.getTimestampNs());
            }
            snapshot = live.snapshot(now, false);
            var raw = snapshot.getResult().getPoints();
            if (!backChanges.isEmpty()) {
                apply(raw, backChanges, adjustedRaw);
                raw = adjustedRaw;
            }
            var shown = view.update(raw, snapshot.getHeight());
            while (emitted < raw.size()) {
                var point = raw.get(emitted);
                var adjusted = shown.get(emitted++);
                System.out.printf(Locale.US, "back\t%d\t%.12f\t%.12f\t%.12f\t%.12f%n", point.getTimestampNs(),
                    point.getEastM(), point.getNorthM(), adjusted.getEastM(), adjusted.getNorthM());
            }
        }
        System.out.printf(Locale.US, "meta\t%d\t%d\t%s\t%s%n", snapshot.getRecoveredStartupSteps(),
            snapshot.getSkippedSteps(), route.getNodes().get(route.getNodes().size()-1).getUpM(), snapshot.getHeight().getCurrentM());
    }
}
