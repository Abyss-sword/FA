package application.cloud.api;

import java.util.Map;

/** 提交结果：备份摘要 + 配额。 */
public record CloudBackupCommitResult(CloudBackupSummary backup, CloudBackupQuota quota) {

    public static CloudBackupCommitResult from(Map<String, Object> json) {
        Object backupRaw = json.get("backup");
        Map<String, Object> backupMap = JsonValues.rawMap(backupRaw);
        Object quotaRaw = json.get("quota");
        Map<String, Object> quotaMap = JsonValues.rawMap(quotaRaw);
        return new CloudBackupCommitResult(CloudBackupSummary.from(backupMap),
                CloudBackupQuota.from(quotaMap));
    }
}

