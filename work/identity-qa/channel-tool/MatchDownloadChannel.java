import com.meituan.android.walle.ChannelReader;
import com.meituan.android.walle.ChannelWriter;
import java.io.File;
import java.util.Map;

/** Compare the public download-channel field on two pre-verified local test builds. */
public final class MatchDownloadChannel {
    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            throw new IllegalArgumentException("Expected the source APK and a project-signed test copy");
        }
        File source = new File(args[0]);
        File testCopy = new File(args[1]);
        Map<String, String> channel = ChannelReader.getMap(source);
        if (channel == null || channel.size() != 1 || !"html5_share_source_qqchat".equals(channel.get("channel"))) {
            throw new IllegalArgumentException("Unexpected public distribution metadata for the pinned release");
        }
        Map<String, String> existing = ChannelReader.getMap(testCopy);
        if (existing != null && !existing.isEmpty()) {
            throw new IllegalArgumentException("The input test copy already has distribution metadata");
        }
        ChannelWriter.put(testCopy, channel.get("channel"));
        if (!channel.equals(ChannelReader.getMap(testCopy))) {
            throw new IllegalStateException("The test copy did not retain the source release's download channel");
        }
        System.out.println("Verified download channel: " + channel.get("channel"));
    }
}
