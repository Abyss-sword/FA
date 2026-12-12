package application.cloud.api;

import java.util.Map;

/** Cloud API 权益记录（本地核心功能永远不依赖该结果）。 */
public record CloudEntitlement(String feature, String status, String source,
                               String expiresAt, Map<String, Object> raw) {

    public CloudEntitlement {
        raw = raw == null ? Map.of() : java.util.Collections.unmodifiableMap(
                new java.util.LinkedHashMap<>(raw));
    }

    static CloudEntitlement from(Map<String, Object> map) {
        return new CloudEntitlement(
                JsonValues.text(map, "feature"),
                JsonValues.text(map, "status"),
                JsonValues.text(map, "source"),
                JsonValues.text(map, "expiresAt", "expires_at"),
                JsonValues.raw(map));
    }
}
