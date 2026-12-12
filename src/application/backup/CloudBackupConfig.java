package application.backup;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 每工作区的云备份本地配置（不含任何密钥/恢复凭据/令牌）。
 *
 * <p>只保存：是否启用、授权范围、当前 keyVersion、恢复信封 id、最近一次备份 id/时间。
 * 文件位于工作区 {@code backup/cloud-backup.json}，明确不进入任何备份。</p>
 */
public record CloudBackupConfig(boolean enabled, BackupScope scope, int keyVersion,
                                String recoveryEnvelopeId, String lastBackupId,
                                String lastBackupAt, String updatedAt) {

    public static final String FORMAT = "FA-CLOUD-BACKUP-CONFIG/1";

    public CloudBackupConfig {
        scope = scope == null ? BackupScope.BASE : scope;
        recoveryEnvelopeId = recoveryEnvelopeId == null ? "" : recoveryEnvelopeId;
        lastBackupId = lastBackupId == null ? "" : lastBackupId;
        lastBackupAt = lastBackupAt == null ? "" : lastBackupAt;
        updatedAt = updatedAt == null ? "" : updatedAt;
    }

    public static CloudBackupConfig disabled() {
        return new CloudBackupConfig(false, BackupScope.BASE, 0, "", "", "", "");
    }

    public CloudBackupConfig withEnabled(boolean value) {
        return new CloudBackupConfig(value, scope, keyVersion, recoveryEnvelopeId, lastBackupId,
                lastBackupAt, Instant.now().toString());
    }

    public CloudBackupConfig withScope(BackupScope value) {
        return new CloudBackupConfig(enabled, value, keyVersion, recoveryEnvelopeId, lastBackupId,
                lastBackupAt, Instant.now().toString());
    }

    public CloudBackupConfig withRecovery(String envelopeId, int version) {
        return new CloudBackupConfig(enabled, scope, version, envelopeId, lastBackupId,
                lastBackupAt, Instant.now().toString());
    }

    public CloudBackupConfig withKeyVersion(int version) {
        return new CloudBackupConfig(enabled, scope, version, recoveryEnvelopeId, lastBackupId,
                lastBackupAt, Instant.now().toString());
    }

    public CloudBackupConfig withLastBackup(String backupId, String at) {
        return new CloudBackupConfig(enabled, scope, keyVersion, recoveryEnvelopeId, backupId, at,
                Instant.now().toString());
    }

    public Map<String, Object> toJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("format", FORMAT);
        json.put("enabled", enabled);
        json.put("scope", scope.toPublicJson());
        json.put("keyVersion", keyVersion);
        json.put("recoveryEnvelopeId", recoveryEnvelopeId);
        json.put("lastBackupId", lastBackupId);
        json.put("lastBackupAt", lastBackupAt);
        json.put("updatedAt", updatedAt);
        return json;
    }

    public static CloudBackupConfig fromJson(Map<String, Object> json) {
        if (!FORMAT.equals(BackupJsonSupport.text(json, "format"))) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "云备份配置格式不支持");
        }
        BackupScope scope = BackupScope.fromPublicJson(BackupJsonSupport.object(json, "scope"));
        return new CloudBackupConfig(BackupJsonSupport.bool(json, "enabled"), scope,
                BackupJsonSupport.integer(json, "keyVersion"),
                BackupJsonSupport.text(json, "recoveryEnvelopeId"),
                BackupJsonSupport.text(json, "lastBackupId"),
                BackupJsonSupport.text(json, "lastBackupAt"),
                BackupJsonSupport.text(json, "updatedAt"));
    }
}

