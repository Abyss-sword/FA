package agent.pi;

import intelligence.JsonText;

import java.util.List;

/**
 * 统一 Provider 能力声明（在线 OpenAI 运行时、离线运行时、Pi 侧车共用语义）。
 *
 * <p>Pi 的能力来自握手 ready 消息；缺省/未知一律按不支持处理，不推断。</p>
 */
public record ProviderCapabilities(int protocolVersion, boolean streaming, List<String> tools,
                                   boolean cancel, boolean heartbeat, boolean usage, boolean proposals,
                                   boolean vision, String modelMode, String modelId,
                                   boolean realModelEnabled, String sessionPersistence) {

    public ProviderCapabilities {
        tools = tools == null ? List.of() : List.copyOf(tools);
        modelMode = modelMode == null ? "unknown" : modelMode;
        modelId = modelId == null ? "unknown" : modelId;
        sessionPersistence = sessionPersistence == null ? "unknown" : sessionPersistence;
    }

    /** 从 ready.capabilities 解析；缺失字段按 false/unknown，绝不猜测能力。 */
    public static ProviderCapabilities fromReady(int protocolVersion, java.util.Map<String, Object> caps) {
        if (caps == null) {
            return unsupported(protocolVersion);
        }
        java.util.Map<String, Object> model = util.SimpleJson.asObject(caps.get("model"));
        List<String> tools = new java.util.ArrayList<>();
        for (Object item : util.SimpleJson.asArray(caps.get("tools"))) {
            if (item instanceof String text) {
                tools.add(text);
            }
        }
        return new ProviderCapabilities(protocolVersion,
                bool(caps, "streaming"), tools, bool(caps, "cancel"), bool(caps, "heartbeat"),
                bool(caps, "usage"), bool(caps, "proposals"), bool(caps, "vision"),
                util.SimpleJson.string(model, "mode"), util.SimpleJson.string(model, "modelId"),
                bool(model, "realModelEnabled"),
                util.SimpleJson.string(caps, "sessionPersistence"));
    }

    /** 不可用/未握手的能力。 */
    public static ProviderCapabilities unsupported(int protocolVersion) {
        return new ProviderCapabilities(protocolVersion, false, List.of(), false, false, false,
                false, false, "none", "none", false, "none");
    }

    private static boolean bool(java.util.Map<String, Object> map, String key) {
        Object value = map == null ? null : map.get(key);
        return value instanceof Boolean flag && flag;
    }

    /** 能力摘要（不含 prompt/Key/路径）。 */
    public String toJson() {
        return JsonText.object()
                .number("protocolVersion", protocolVersion)
                .bool("streaming", streaming)
                .strings("tools", tools)
                .bool("cancel", cancel)
                .bool("heartbeat", heartbeat)
                .bool("usage", usage)
                .bool("proposals", proposals)
                .bool("vision", vision)
                .string("modelMode", modelMode)
                .string("modelId", modelId)
                .bool("realModelEnabled", realModelEnabled)
                .string("sessionPersistence", sessionPersistence)
                .build();
    }
}