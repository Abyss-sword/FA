package agent.pi;

import intelligence.JsonText;
import util.SimpleJson;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Pi Sidecar JSONL 协议 v1 编解码（与 M0 PoC 协议兼容）。 */
public final class PiProtocol {

    public static final int VERSION = 1;
    public static final int MAX_MESSAGE_BYTES = 256 * 1024;
    public static final int MAX_USER_TEXT_BYTES = 16 * 1024;
    public static final int MAX_TOOL_RESULT_BYTES = 128 * 1024;
    public static final int MAX_TOOL_CALLS = 32;
    public static final int MAX_DEADLINE_MS = 600_000;

    private PiProtocol() {
    }

    /** 握手 ready 信息（能力/限制/隔离/运行时；不包含 prompt/Key/路径之外的隐私）。 */
    public record Ready(int protocolVersion, ProviderCapabilities capabilities,
                        Map<String, Object> limits, Map<String, Object> isolation,
                        Map<String, Object> runtime, Map<String, Object> raw) {
    }

    /** 解析单行 JSON；格式/协议错误抛 IllegalArgumentException（不打印原始内容）。 */
    public static Map<String, Object> parse(String line) {
        if (line == null || line.isBlank()) {
            throw new IllegalArgumentException("empty message");
        }
        int bytes = line.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > MAX_MESSAGE_BYTES) {
            throw new IllegalArgumentException("message exceeds max bytes: " + bytes);
        }
        Object parsed = SimpleJson.parse(line);
        if (!(parsed instanceof Map<?, ?>)) {
            throw new IllegalArgumentException("message must be a JSON object");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> message = (Map<String, Object>) parsed;
        Object version = message.get("v");
        if (!(version instanceof Number number) || number.intValue() != VERSION) {
            throw new IllegalArgumentException("unsupported protocol version");
        }
        Object type = message.get("type");
        if (!(type instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException("message.type is required");
        }
        return message;
    }

    /** 序列化为单行 JSON（键按插入顺序；仅支持 JSON 值类型）。 */
    public static String encode(Map<String, Object> message) {
        if (message == null) {
            throw new IllegalArgumentException("message is null");
        }
        String json = toJson(message);
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_MESSAGE_BYTES) {
            throw new IllegalArgumentException("message exceeds max bytes");
        }
        return json;
    }

    /** 解析 ready 消息；非 ready 返回 null。 */
    public static Ready parseReady(Map<String, Object> message) {
        if (message == null || !"ready".equals(message.get("type"))) {
            return null;
        }
        int version = message.get("protocolVersion") instanceof Number number
                ? number.intValue() : VERSION;
        Map<String, Object> caps = object(message.get("capabilities"));
        Map<String, Object> limits = object(message.get("limits"));
        Map<String, Object> isolation = object(message.get("isolation"));
        Map<String, Object> runtime = object(message.get("runtime"));
        return new Ready(version, ProviderCapabilities.fromReady(version, caps), limits,
                isolation, runtime, Map.copyOf(message));
    }

    public static Map<String, Object> hello(String id) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("v", VERSION);
        message.put("type", "hello");
        message.put("id", id);
        message.put("protocolVersion", VERSION);
        return message;
    }

    public static Map<String, Object> runStart(String id, String runId, String userText,
                                                int maxToolCalls, int maxTurns, long deadlineMs,
                                                long toolResultTimeoutMs, String sessionId) {
        Map<String, Object> budget = new LinkedHashMap<>();
        budget.put("maxToolCalls", Math.max(1, Math.min(maxToolCalls, MAX_TOOL_CALLS)));
        budget.put("maxTurns", Math.max(1, Math.min(maxTurns, 24)));
        budget.put("deadlineMs", Math.max(100L, Math.min(deadlineMs, MAX_DEADLINE_MS)));
        budget.put("toolResultTimeoutMs", Math.max(100L, Math.min(toolResultTimeoutMs, 60_000L)));
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("v", VERSION);
        message.put("type", "run.start");
        message.put("id", id);
        message.put("runId", runId);
        message.put("userText", truncateUtf8(userText, MAX_USER_TEXT_BYTES));
        message.put("budget", budget);
        if (sessionId != null && !sessionId.isBlank()) {
            message.put("sessionId", sessionId);
        }
        return message;
    }

    public static Map<String, Object> runCancel(String id, String runId) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("v", VERSION);
        message.put("type", "run.cancel");
        message.put("id", id);
        message.put("runId", runId);
        return message;
    }

    public static Map<String, Object> toolResult(String runId, String callId, boolean ok,
                                                  Object data, String errorCode, String message) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("v", VERSION);
        result.put("type", "tool.result");
        result.put("runId", runId);
        result.put("callId", callId);
        result.put("ok", ok);
        result.put("data", data == null ? new LinkedHashMap<>() : data);
        if (!ok) {
            result.put("errorCode", errorCode == null ? "TOOL_ERROR" : errorCode);
            if (message != null && !message.isBlank()) {
                result.put("message", truncateUtf8(message, 500));
            }
        }
        return result;
    }

    public static Map<String, Object> shutdown() {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("v", VERSION);
        message.put("type", "shutdown");
        return message;
    }

    /** UTF-8 安全截断（按字符边界，不切坏多字节字符）。 */
    public static String truncateUtf8(String text, int maxBytes) {
        if (text == null) {
            return "";
        }
        if (text.getBytes(StandardCharsets.UTF_8).length <= maxBytes) {
            return text;
        }
        int end = text.length();
        while (end > 0 && text.substring(0, end).getBytes(StandardCharsets.UTF_8).length > maxBytes) {
            end--;
        }
        return text.substring(0, end) + "…";
    }

    static Map<String, Object> object(Object value) {
        if (value instanceof Map<?, ?> map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> result = (Map<String, Object>) map;
            return result;
        }
        return Map.of();
    }

    @SuppressWarnings("unchecked")
    private static String toJson(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof String text) {
            return JsonText.quote(text);
        }
        if (value instanceof Boolean flag) {
            return JsonText.bool(flag);
        }
        if (value instanceof Number number) {
            return JsonText.number(number.doubleValue());
        }
        if (value instanceof Map<?, ?> map) {
            StringBuilder json = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!first) {
                    json.append(',');
                }
                first = false;
                json.append(JsonText.quote(String.valueOf(entry.getKey()))).append(':');
                json.append(toJson(entry.getValue()));
            }
            return json.append('}').toString();
        }
        if (value instanceof Iterable<?> iterable) {
            StringBuilder json = new StringBuilder("[");
            boolean first = true;
            for (Object item : iterable) {
                if (!first) {
                    json.append(',');
                }
                first = false;
                json.append(toJson(item));
            }
            return json.append(']').toString();
        }
        if (value.getClass().isArray()) {
            int length = java.lang.reflect.Array.getLength(value);
            List<Object> list = new ArrayList<>();
            for (int i = 0; i < length; i++) {
                list.add(java.lang.reflect.Array.get(value, i));
            }
            return toJson(list);
        }
        return JsonText.quote(String.valueOf(value));
    }
}