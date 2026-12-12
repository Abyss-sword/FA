package application.cloud.api;

import java.util.Map;

/**
 * Cloud API 设备记录。{@code deviceKey}/{@code sessionId} 只在设备登记响应中保证存在；
 * 列表响应可能只带 deviceKey（会话按需查询）。设备键不是凭据，但仍按个人标识处理。
 */
public record CloudDevice(String id, String deviceKey, String sessionId, String workspaceId,
                          String name, String platform, String state, String createdAt,
                          String revokedAt, Map<String, Object> raw) {

    public CloudDevice {
        raw = raw == null ? Map.of() : java.util.Collections.unmodifiableMap(
                new java.util.LinkedHashMap<>(raw));
    }

    static CloudDevice from(Map<String, Object> map) {
        return new CloudDevice(
                JsonValues.text(map, "id", "deviceId", "device_id"),
                JsonValues.text(map, "deviceKey", "device_key"),
                JsonValues.text(map, "sessionId", "session_id"),
                JsonValues.text(map, "workspaceId", "workspace_id"),
                JsonValues.text(map, "name"),
                JsonValues.text(map, "platform"),
                JsonValues.text(map, "state", "status"),
                JsonValues.text(map, "createdAt", "created_at"),
                JsonValues.text(map, "revokedAt", "revoked_at"),
                JsonValues.raw(map));
    }
}