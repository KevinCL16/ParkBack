import edu.utdallas.parkback.HeightPoint;
import edu.utdallas.parkback.HeightTrace;
import edu.utdallas.parkback.ReturnPathAlignment;
import edu.utdallas.parkback.ReturnRoute3D;
import edu.utdallas.parkback.ReturnShapeAlignment;
import edu.utdallas.parkback.RouteNode;
import edu.utdallas.parkback.TrajectoryPoint;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Feed the Android matcher the baseline APK's chronological horizontal and height trace. */
class ReplayShape {
    private static List<String[]> read(Path file, String kind) throws Exception {
        try (var lines = Files.lines(file)) {
            return lines.filter(line -> line.startsWith(kind + "\t"))
                        .map(line -> line.split("\t")).toList();
        }
    }

    private static Double height(String value) {
        return value.equals("null") || value.equals("NaN") ? null : Double.valueOf(value);
    }

    public static void main(String[] args) throws Exception {
        boolean verifyDisplay = args.length == 3 && args[0].equals("--verify-display");
        int start = verifyDisplay ? 1 : 0;
        if (args.length != start + 2) throw new IllegalArgumentException("Expected reference TSV and observed TSV");
        var referenceFile = Path.of(args[start]);
        var observedFile = Path.of(args[start + 1]);
        var route = read(referenceFile, "reference");
        var refHeight = read(referenceFile, "reference_height");
        var points = read(observedFile, "live_point");
        var liveHeight = read(observedFile, "live_height");
        if (route.size() != refHeight.size() || points.size() != liveHeight.size()) {
            throw new IllegalArgumentException("Trace missing a height entry, including explicit nulls");
        }
        var nodes = new ArrayList<RouteNode>();
        for (int i = 0; i < route.size(); i++) {
            nodes.add(new RouteNode(Double.parseDouble(route.get(i)[1]), Double.parseDouble(route.get(i)[2]),
                                    height(refHeight.get(i)[1])));
        }
        var savedRoute = new ReturnRoute3D("replay", nodes, List.of());
        var matcher = new ReturnShapeAlignment(savedRoute);
        var display = verifyDisplay ? new ReturnPathAlignment(savedRoute) : null;
        var walk = new ArrayList<TrajectoryPoint>();
        var heights = new ArrayList<HeightPoint>();
        for (int i = 0; i < points.size(); i++) {
            var point = points.get(i);
            long time = Long.parseLong(point[1]);
            var raw = new TrajectoryPoint(time, Double.parseDouble(point[2]), Double.parseDouble(point[3]));
            var baseline = new TrajectoryPoint(time, Double.parseDouble(point[4]), Double.parseDouble(point[5]));
            var up = height(liveHeight.get(i)[1]);
            var estimate = matcher.step(raw, baseline, up);
            if (verifyDisplay) {
                walk.add(raw);
                if (up != null) heights.add(new HeightPoint(time, up, false));
                var height = up != null ? new HeightTrace(heights, 1000., 0., List.of()) : null;
                var position = display.update(walk, height).get(i);
                if (Math.hypot(position.getEastM() - estimate.getEastM(), position.getNorthM() - estimate.getNorthM()) > 1.e-8) {
                    throw new IllegalStateException("Display and matcher differ at " + time);
                }
            }
            System.out.printf(Locale.US, "candidate\t%d\t%.12f\t%.12f%n", time, estimate.getEastM(), estimate.getNorthM());
        }
        System.out.printf(Locale.US, "matches\t%d\t%d%n", matcher.getMatchedWindows(), matcher.getCommittedWindows());
    }
}
