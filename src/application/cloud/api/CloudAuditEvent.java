package application.cloud.api;

import java.util.Map;

/** Cloud API 审计事件（字段以服务端冻结契约为准，raw 保留完整 JSON）。 */
public record CloudAuditEvent(String id, String action, String actor, String occurredAt,
                              String requestId, Map<String, Object> raw) {

    public CloudAuditEvent {
        raw = raw == null ? Map.of() : java.util.Collections.unmodifiableMap(
                new java.util.LinkedHashMap<>(raw));
    }

    static CloudAuditEvent from(Map<String, Object> map) {
        return new CloudAuditEvent(
                JsonValues.text(map, "id", "eventId", "event_id"),
                JsonValues.text(map, "action", "type", "eventType", "event_type"),
                JsonValues.text(map, "actor", "actorId", "actor_id"),
                JsonValues.text(map, "occurredAt", "occurred_at", "createdAt", "created_at"),
                JsonValues.text(map, "requestId", "request_id"),
                JsonValues.raw(map));
    }
}
