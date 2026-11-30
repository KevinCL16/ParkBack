import edu.utdallas.parkback.LearnedStepModel;
import edu.utdallas.parkback.PdrReconstructor;
import edu.utdallas.parkback.RecordingReader;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

class VerifyLearnedPreview {
    public static void main(String[] args) throws Exception {
        var recording = RecordingReader.INSTANCE.read(new File(args[0]), true, null, null);
        var profile = LearnedStepModel.Companion.fromJson(Files.readString(Path.of(args[1])));
        var result = PdrReconstructor.INSTANCE.reconstruct(recording, recording.getRecordedStepLengthM(),
            false, recording.getRecordedLengthConfig(), profile);
        var points = result.getPoints();
        for (var point : points) {
            System.out.printf(Locale.US, "%d\t%.12f\t%.12f%n",
                point.getTimestampNs(), point.getEastM(), point.getNorthM());
        }
    }
}
