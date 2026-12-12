package application.cloud.api;

import java.util.Map;

/** Cloud API 工作区（服务端 UUID 为 id，clientWorkspaceId 是本地 ws-id 的显式绑定键）。 */
public record CloudWorkspace(String id, String clientWorkspaceId, String displayName, long schemaVersion,
                             String state, String role, String createdAt, String updatedAt,
                             Map<String, Object> raw) {

    public CloudWorkspace {
        raw = raw == null ? Map.of() : java.util.Collections.unmodifiableMap(
                new java.util.LinkedHashMap<>(raw));
    }

    static CloudWorkspace from(Map<String, Object> map) {
        return new CloudWorkspace(
                JsonValues.text(map, "id", "workspaceId", "workspace_id"),
                JsonValues.text(map, "clientWorkspaceId", "client_workspace_id"),
                JsonValues.text(map, "displayName", "display_name", "name"),
                JsonValues.number(map, 0L, "schemaVersion", "schema_version"),
                JsonValues.text(map, "state", "status"),
                JsonValues.text(map, "role"),
                JsonValues.text(map, "createdAt", "created_at"),
                JsonValues.text(map, "updatedAt", "updated_at"),
                JsonValues.raw(map));
    }
}
