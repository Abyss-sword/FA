package application.cloud.api;

import java.util.Map;

/** 备份历史条目（公开清单摘要）。 */
public record CloudBackupSummary(String backupId, String state, String createdAt,
                                 String committedAt, int schemaVersion, CloudBackupScope scope,
                                 int keyVersion, int chunkCount, long plaintextBytes,
                                 long ciphertextBytes, String deviceLabel,
                                 String retentionExpiresAt) {

    public static CloudBackupSummary from(Map<String, Object> json) {
        return new CloudBackupSummary(
                text(json, "backupId"), text(json, "state"), text(json, "createdAt"),
                text(json, "committedAt"),
                (int) JsonValues.number(json, 0, "schemaVersion"),
                CloudBackupScope.from(JsonValues.rawMap(json.get("scope"))),
                (int) JsonValues.number(json, 1, "keyVersion"),
                (int) JsonValues.number(json, 0, "chunkCount"),
                JsonValues.number(json, 0, "plaintextBytes"),
                JsonValues.number(json, 0, "ciphertextBytes"),
                text(json, "deviceLabel"), text(json, "retentionExpiresAt"));
    }

    private static String text(Map<String, Object> json, String key) {
        String value = JsonValues.text(json, key);
        return value == null ? "" : value;
    }
}

