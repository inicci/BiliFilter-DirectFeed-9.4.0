import com.android.zipflinger.BytesSource;
import com.android.zipflinger.ZipArchive;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** In-place ZIP update using the Android SDK. Untouched assets retain their on-disk layout. */
public final class UpdateFeedArchive {
    public static void main(String[] args) throws Exception {
        Path source = Path.of(args[0]), output = Path.of(args[1]), replacements = Path.of(args[2]);
        try (ZipFile original = new ZipFile(source.toFile()); ZipArchive target = new ZipArchive(output)) {
            for (int i = 3; i < args.length; i++) {
                String name = args[i];
                ZipEntry previous = original.getEntry(name);
                if (previous != null) target.delete(name);
                if (previous == null && !name.equals("classes31.dex")) {
                    throw new IllegalArgumentException("Unexpected new entry " + name);
                }
                int compression = previous != null && previous.getMethod() == ZipEntry.STORED ? 0 : 6;
                BytesSource replacement = new BytesSource(replacements.resolve(name), name, compression);
                if (compression == 0) replacement.align(4);
                target.add(replacement);
            }
        }
    }
}
