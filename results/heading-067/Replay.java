import edu.utdallas.parkback.PdrReconstructor;
import edu.utdallas.parkback.RecordingReader;
import java.io.File;
import java.util.Locale;

/** Exports the exact Android baseline positions and step lengths from local development ZIPs. */
class Replay {
    public static void main(String[] args) {
        boolean lossless = args.length > 0 && args[0].equals("--lossless");
        String rowFormat = lossless ? "%s\t%d\t%a\t%a\t%a%n" : "%s\t%d\t%.12f\t%.12f\t%.12f%n";
        for (int input = lossless ? 1 : 0; input < args.length; input++) {
            String path = args[input];
            var recording = RecordingReader.INSTANCE.read(new File(path), false, null, null);
            var result = PdrReconstructor.INSTANCE.reconstruct(
                recording, recording.getRecordedStepLengthM(), false, recording.getRecordedLengthConfig());
            for (int i = 0; i < result.getPoints().size(); i++) {
                var p = result.getPoints().get(i);
                System.out.printf(Locale.US, rowFormat, recording.getSessionId(), p.getTimestampNs(),
                    p.getEastM(), p.getNorthM(), i == 0 ? 0.0 : result.getStepLengthsM().get(i - 1));
            }
        }
    }
}
