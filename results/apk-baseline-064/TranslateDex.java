import com.googlecode.d2j.dex.Dex2jar;
import java.nio.file.Files;
import java.nio.file.Path;

/** Translate an app DEX extracted from a verified ParkBack APK for JVM replay. */
class TranslateDex {
    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Expected input DEX and output classes directory");
        var output = Files.createDirectories(Path.of(args[1]));
        Dex2jar.from(Path.of(args[0]).toFile()).to(output);
    }
}
