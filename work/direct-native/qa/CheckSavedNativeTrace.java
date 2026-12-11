import dev.tongyu.bilifilter.config.LocalNativeTrace;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

class CheckSavedNativeTrace {
    public static void main(String[] args) throws Exception {
        String result;
        try (Reader in = Files.newBufferedReader(Path.of(args[0]), StandardCharsets.UTF_8)) {
            result = LocalNativeTrace.INSTANCE.read(in, "dev.tongyu.bilifilter.client", Integer.parseInt(args[1]));
        }
        if (result == null || !result.contains(args[2])) throw new AssertionError("Unexpected trace");
        System.out.println("PID " + args[1] + ": " + result.lines().limit(2).toList());
    }
}
