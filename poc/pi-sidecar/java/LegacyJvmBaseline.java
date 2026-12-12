import java.net.http.HttpClient;
import java.time.Duration;

/**
 * Legacy Java AI runtime baseline: JVM cold start + java.net.http.HttpClient
 * construction, mirroring what AiChatService does per chat call (see
 * src/service/AiChatService.java). It performs NO network request and touches
 * no user data; used only to compare process-start cost with the Node sidecar.
 */
public final class LegacyJvmBaseline {
    public static void main(String[] args) {
        long start = System.nanoTime();
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        String endpoint = "http://127.0.0.1:1/v1/chat/completions";
        String body = "{\"model\":\"configured-model\",\"temperature\":0.6,\"messages\":[" +
                "{\"role\":\"system\",\"content\":\"FA fitness assistant\"}," +
                "{\"role\":\"user\",\"content\":\"analyze bench press last 4 weeks\"}]}";
        long ready = System.nanoTime();
        System.out.println("LEGACY_JVM_BASELINE_READY_MS=" + String.format(java.util.Locale.ROOT, "%.3f", (ready - start) / 1_000_000.0));
        System.out.println("client=" + (client != null) + " bodyBytes=" + body.length() + " endpoint=" + endpoint);
    }
}
