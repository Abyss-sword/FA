package agent;

import intelligence.JsonText;

/**
 * 一次工具调用的结果信封。
 *
 * <p>{@code payloadJson} 使用固定字段：{@code ok/tool/asOf/algorithmVersion/dataCompleteness/
 * evidenceRefs/truncated/data}，错误时 {@code data} 为 {@code {"code":...,"message":...}}。
 * 缺失数据用 JSON null 表达，绝不写 0 冒充。</p>
 *
 * @param toolName          工具名
 * @param ok                是否成功
 * @param needsConfirmation 是否只创建了等待用户确认的提案（未写业务数据）
 * @param payloadJson       结构化结果 JSON
 * @param errorCode         失败时的错误码；成功为 null
 */
public record ToolResult(String toolName, boolean ok, boolean needsConfirmation,
                         String payloadJson, String errorCode) {

    public ToolResult {
        toolName = toolName == null ? "" : toolName.trim();
        errorCode = ok ? null : (errorCode == null || errorCode.isBlank() ? "INTERNAL" : errorCode);
    }

    /** 成功结果。 */
    public static ToolResult ok(String toolName, String payloadJson) {
        return new ToolResult(toolName, true, false, payloadJson, null);
    }

    /** 成功创建待确认提案。 */
    public static ToolResult confirmation(String toolName, String payloadJson) {
        return new ToolResult(toolName, true, true, payloadJson, null);
    }

    /** 失败结果：统一信封，带标准字段，便于模型/UI 稳定解析。 */
    public static ToolResult error(String toolName, String errorCode, String message) {
        String data = JsonText.object()
                .string("code", errorCode)
                .string("message", message)
                .build();
        String payload = JsonText.object()
                .bool("ok", false)
                .string("tool", toolName)
                .string("asOf", null)
                .string("algorithmVersion", AgentVersion.TOOL_CONTRACT)
                .string("dataCompleteness", "INSUFFICIENT")
                .strings("evidenceRefs", java.util.List.of())
                .bool("truncated", false)
                .field("data", data)
                .build();
        return new ToolResult(toolName, false, false, payload, errorCode);
    }

    /** 工具结果事件负载。 */
    public String toJson() {
        return JsonText.object()
                .string("tool", toolName)
                .bool("ok", ok)
                .bool("needsConfirmation", needsConfirmation)
                .field("payload", payloadJson == null ? "null" : payloadJson)
                .string("errorCode", errorCode)
                .build();
    }
}
