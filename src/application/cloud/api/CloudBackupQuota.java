package application.cloud.api;

import java.util.Map;

/** 云备份容量/保留策略/最近状态。 */
public record CloudBackupQuota(long usedBytes, long quotaBytes, long remainingBytes,
                               long backupCount, int maxVersions, long maxBytes, int keepDays) {

    public static CloudBackupQuota from(Map<String, Object> json) {
        return new CloudBackupQuota(
                JsonValues.number(json, 0, "usedBytes"),
                JsonValues.number(json, 0, "quotaBytes"),
                JsonValues.number(json, 0, "remainingBytes"),
                JsonValues.number(json, 0, "backupCount"),
                (int) JsonValues.number(json, 10, "maxVersions"),
                JsonValues.number(json, 0, "maxBytes"),
                (int) JsonValues.number(json, 90, "keepDays"));
    }
}

