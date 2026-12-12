package agent;

import service.AiAnalysisService;
import util.AppPreferences;
import util.SimpleJson;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * OpenAI 兼容 Chat Completions + tools 的受控客户端。
 *
 * <p>只发送到用户配置的 endpoint；不记录/不返回 API Key；HTTP 错误与模型错误统一抛出
 * IllegalStateException，由运行时转成 ERROR 事件。</p>
 */
public final class OnlineToolClient {

    /** 模型要求执行的一次工具调用。 */
    public record ToolCall(String id, String name, String argumentsJson) {
    }

    /** 模型侧上报的用量；缺失时 available=false（不能按 0 计费）。 */
    public record Usage(int inputTokens, int outputTokens, int cachedTokens, int totalTokens) {
        public static Usage unknown() {
            return new Usage(-1, -1, -1, -1);
        }

        public boolean available() {
            return totalTokens >= 0;
        }

        public Usage plus(Usage other) {
            if (other == null || !other.available()) {
                return this;
            }
            if (!available()) {
                return other;
            }
            return new Usage(Math.max(0, inputTokens) + Math.max(0, other.inputTokens),
                    Math.max(0, outputTokens) + Math.max(0, other.outputTokens),
                    Math.max(0, cachedTokens) + Math.max(0, other.cachedTokens),
                    totalTokens + other.totalTokens);
        }
    }

    /** 一次模型回复。 */
    public record Reply(String content, List<ToolCall> toolCalls, Usage usage, String finishReason) {
        public Reply {
            content = content == null ? "" : content;
            toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
            usage = usage == null ? Usage.unknown() : usage;
        }
    }

    /** 便于测试注入的 HTTP 传输。 */
    @FunctionalInterface
    public interface Transport {
        String post(String endpoint, String body, String apiKey) throws Exception;
    }

    private final Transport transport;

    public OnlineToolClient() {
        this(new HttpTransport());
    }

    OnlineToolClient(Transport transport) {
        this.transport = transport == null ? new HttpTransport() : transport;
    }

    public boolean configured() {
        return AiAnalysisService.isConfigured();
    }

    public Reply chat(String messagesJson, String toolsJson) {
        if (!configured()) {
            throw new IllegalStateException("AI_NOT_CONFIGURED");
        }
        String endpoint = AppPreferences.getString(AiAnalysisService.KEY_ENDPOINT, "").trim();
        String model = AppPreferences.getString(AiAnalysisService.KEY_MODEL, "").trim();
        String apiKey = AiAnalysisService.loadApiKey();
        String body = "{\"model\":" + AiAnalysisService.quote(model)
                + ",\"temperature\":0.2,\"messages\":" + messagesJson
                + ",\"tools\":" + toolsJson + ",\"tool_choice\":\"auto\"}";
        String response;
        try {
            response = transport.post(endpoint, body, apiKey);
        } catch (IllegalStateException error) {
            throw error;
        } catch (Exception error) {
            throw new IllegalStateException("模型调用失败：" + error.getMessage(), error);
        }
        return parse(response);
    }

    static Reply parse(String responseBody) {
        Map<String, Object> root = SimpleJson.asObject(SimpleJson.parse(responseBody));
        List<Object> choices = SimpleJson.asArray(root.get("choices"));
        if (choices.isEmpty()) {
            throw new IllegalStateException("模型响应缺少 choices");
        }
        Map<String, Object> choice = SimpleJson.asObject(choices.get(0));
        Map<String, Object> message = SimpleJson.asObject(choice.get("message"));
        String content = SimpleJson.string(message, "content");
        List<ToolCall> calls = new ArrayList<>();
        for (Object item : SimpleJson.asArray(message.get("tool_calls"))) {
            Map<String, Object> call = SimpleJson.asObject(item);
            Map<String, Object> function = SimpleJson.asObject(call.get("function"));
            String name = SimpleJson.string(function, "name");
            String arguments = SimpleJson.string(function, "arguments");
            if (name == null || name.isBlank()) {
                continue;
            }
            calls.add(new ToolCall(SimpleJson.string(call, "id"), name,
                    arguments == null || arguments.isBlank() ? "{}" : arguments));
        }
        return new Reply(content, calls, parseUsage(root.get("usage")),
                SimpleJson.string(choice, "finish_reason"));
    }

    private static Usage parseUsage(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            return Usage.unknown();
        }
        Map<String, Object> usage = SimpleJson.asObject(map);
        Object total = usage.get("total_tokens");
        if (!(total instanceof Number)) {
            return Usage.unknown();
        }
        int totalTokens = ((Number) total).intValue();
        int input = (int) SimpleJson.number(usage, "prompt_tokens", 0);
        int output = (int) SimpleJson.number(usage, "completion_tokens", 0);
        int cached = 0;
        Object details = usage.get("prompt_tokens_details");
        if (details instanceof Map<?, ?> detailMap) {
            cached = (int) SimpleJson.number(SimpleJson.asObject(detailMap), "cached_tokens", 0);
        }
        return new Usage(input, output, cached, totalTokens);
    }

    private static final class HttpTransport implements Transport {
        @Override
        public String post(String endpoint, String body, String apiKey) throws Exception {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(10)).build();
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(120))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body));
            if (apiKey != null && !apiKey.isBlank()) {
                builder.header("Authorization", "Bearer " + apiKey.trim());
            }
            HttpResponse<String> response = client.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                String errorBody = response.body() == null ? "" : response.body();
                if (errorBody.length() > 300) {
                    errorBody = errorBody.substring(0, 300);
                }
                throw new IllegalStateException("HTTP " + response.statusCode()
                        + (errorBody.isBlank() ? "" : ": " + errorBody));
            }
            return response.body();
        }
    }
}
