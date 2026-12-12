package application.backup;

import java.util.LinkedHashMap;
import java.util.Map;

/** 本地备份回执（不含健康内容），用于历史列表与恢复定位。 */
public record BackupReceipt(String format, String fileName, String backupId, String createdAt,
                            int schemaVersion, int keyVersion, int chunkSize, int chunkCount,
                            long plaintextBytes, long ciphertextBytes, String contentSha256,
                            BackupScope scope, boolean photoKeyIncluded, String appVersion) {

    public static final String FORMAT = "FA-BACKUP-RECEIPT/1";

    public BackupReceipt {
        if (!FORMAT.equals(format)) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "备份回执格式不支持");
        }
        if (fileName == null || fileName.isBlank() || backupId == null || backupId.isBlank()) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "备份回执标识为空");
        }
        if (schemaVersion < 1 || keyVersion < 1) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "备份回执版本非法");
        }
        if (chunkSize < 65536 || chunkCount < 1 || ciphertextBytes <= 0
                || ciphertextBytes < plaintextBytes) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "备份回执分块非法");
        }
        if (contentSha256 == null || !contentSha256.matches("[0-9a-f]{64}")) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "备份回执哈希非法");
        }
        if (scope == null) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "备份回执范围为空");
        }
    }

    public Map<String, Object> toJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("format", format);
        json.put("fileName", fileName);
        json.put("backupId", backupId);
        json.put("createdAt", createdAt);
        json.put("schemaVersion", schemaVersion);
        json.put("keyVersion", keyVersion);
        json.put("chunkSize", chunkSize);
        json.put("chunkCount", chunkCount);
        json.put("plaintextBytes", plaintextBytes);
        json.put("ciphertextBytes", ciphertextBytes);
        json.put("contentSha256", contentSha256);
        json.put("scope", scope.toPublicJson());
        json.put("photoKeyIncluded", photoKeyIncluded);
        json.put("appVersion", appVersion == null ? "" : appVersion);
        return json;
    }

    public static BackupReceipt fromJsonText(String text) {
        Map<String, Object> json = BackupJson.parseObject(text);
        String format = BackupJsonSupport.text(json, "format");
        if (!FORMAT.equals(format)) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "备份回执格式不支持");
        }
        BackupScope scope = BackupScope.fromPublicJson(BackupJsonSupport.object(json, "scope"));
        String sha = BackupJsonSupport.text(json, "contentSha256");
        int keyVersion = BackupJsonSupport.integer(json, "keyVersion");
        String backupId = BackupJsonSupport.text(json, "backupId");
        if (backupId.isBlank()) {
            // 兼容早期只写公开清单的回执：用容器哈希派生稳定标识。
            backupId = "bk-local-" + sha.substring(0, 16);
        }
        return new BackupReceipt(format, BackupJsonSupport.text(json, "fileName"), backupId,
                BackupJsonSupport.text(json, "createdAt"),
                BackupJsonSupport.integer(json, "schemaVersion"), keyVersion,
                BackupJsonSupport.integer(json, "chunkSize"),
                BackupJsonSupport.integer(json, "chunkCount"),
                BackupJsonSupport.longValue(json, "plaintextBytes"),
                BackupJsonSupport.longValue(json, "ciphertextBytes"), sha, scope,
                BackupJsonSupport.bool(json, "photoKeyIncluded"),
                BackupJsonSupport.text(json, "appVersion"));
    }
}

