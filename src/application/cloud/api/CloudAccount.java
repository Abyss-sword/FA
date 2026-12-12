package application.cloud.api;

import java.util.Map;

/** Cloud API /accounts/me 的账号公开资料。 */
public record CloudAccount(String id, String email, String displayName, String status,
                           String createdAt, String updatedAt, Map<String, Object> raw) {

    public CloudAccount {
        raw = raw == null ? Map.of() : java.util.Collections.unmodifiableMap(
                new java.util.LinkedHashMap<>(raw));
    }

    static CloudAccount from(Map<String, Object> map) {
        return new CloudAccount(
                JsonValues.text(map, "id", "accountId", "account_id"),
                JsonValues.text(map, "email"),
                JsonValues.text(map, "displayName", "display_name", "name"),
                JsonValues.text(map, "status"),
                JsonValues.text(map, "createdAt", "created_at"),
                JsonValues.text(map, "updatedAt", "updated_at"),
                JsonValues.raw(map));
    }

    @Override
    public String toString() {
        return "CloudAccount{id=" + id + ", status=" + status + ", email=***}";
    }
}
