import java.nio.file.Files;
import java.nio.file.Path;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;

/** Recompute JVM verifier frames in the translated classes without changing app source. */
class AddStackMaps {
    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Expected input and output class directories");
        var source = Path.of(args[0]);
        var target = Path.of(args[1]);
        try (var paths = Files.walk(source)) {
            for (var path : paths.filter(file -> file.toString().endsWith(".class")).toList()) {
                var reader = new ClassReader(Files.readAllBytes(path));
                var writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
                reader.accept(writer, ClassReader.SKIP_FRAMES);
                var output = target.resolve(source.relativize(path));
                Files.createDirectories(output.getParent());
                Files.write(output, writer.toByteArray());
            }
        }
    }
}
