package application.cloud.api;

import java.util.Map;

/** 备份详情（公开清单 + 容器元数据）。 */
public record CloudBackupDetail(String backupId, String state, String createdAt,
                                String committedAt, int schemaVersion, CloudBackupScope scope,
                                int keyVersion, int chunkSize, int chunkCount,
                                long plaintextBytes, long ciphertextBytes, String contentSha256,
                                String containerFormat, String cipherSuite, String deviceLabel,
                                String retentionExpiresAt) {

    public static CloudBackupDetail from(Map<String, Object> json) {
        return new CloudBackupDetail(
                text(json, "backupId"), text(json, "state"), text(json, "createdAt"),
                text(json, "committedAt"),
                (int) JsonValues.number(json, 0, "schemaVersion"),
                CloudBackupScope.from(JsonValues.rawMap(json.get("scope"))),
                (int) JsonValues.number(json, 1, "keyVersion"),
                (int) JsonValues.number(json, 1048576, "chunkSize"),
                (int) JsonValues.number(json, 0, "chunkCount"),
                JsonValues.number(json, 0, "plaintextBytes"),
                JsonValues.number(json, 0, "ciphertextBytes"),
                text(json, "contentSha256"), text(json, "containerFormat"),
                text(json, "cipherSuite"), text(json, "deviceLabel"),
                text(json, "retentionExpiresAt"));
    }

    private static String text(Map<String, Object> json, String key) {
        String value = JsonValues.text(json, key);
        return value == null ? "" : value;
    }
}

