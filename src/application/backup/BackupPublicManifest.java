package application.backup;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 云端公开清单：只含范围、尺寸、Schema、密钥版本与容器哈希，绝不含健康内容。
 */
public record BackupPublicManifest(String containerFormat, String cipherSuite, int schemaVersion,
                                   int keyVersion, int chunkSize, int chunkCount,
                                   long plaintextBytes, long ciphertextBytes, String contentSha256,
                                   BackupScope scope, String createdAt, String deviceLabel) {

    public static final String CONTAINER_FORMAT = "FABK-1";
    public static final String CIPHER_SUITE = "AES-256-GCM-CHUNKED-1";

    public BackupPublicManifest {
        if (schemaVersion < 1) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "Schema 版本非法");
        }
        if (keyVersion < 1) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "密钥版本非法");
        }
        if (chunkSize < 65536 || chunkSize > 4 * 1024 * 1024) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "分块大小非法");
        }
        if (chunkCount < 1 || chunkCount > 4096) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "分块数量非法");
        }
        if (plaintextBytes < 0 || ciphertextBytes <= 0 || ciphertextBytes < plaintextBytes) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "容器大小不一致");
        }
        long expectedChunks = (ciphertextBytes - 1) / chunkSize + 1;
        if (chunkCount != (int) expectedChunks) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "传输分块数量与容器大小不一致");
        }
        if (contentSha256 == null || !contentSha256.matches("[0-9a-f]{64}")) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "容器哈希非法");
        }
        if (scope == null) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "备份范围为空");
        }
    }

    @SuppressWarnings("unchecked")
    public static BackupPublicManifest fromJson(Map<String, Object> json) {
        BackupScope scope = BackupScope.fromPublicJson(BackupJsonSupport.object(json, "scope"));
        return new BackupPublicManifest(
                BackupJsonSupport.text(json, "containerFormat"),
                BackupJsonSupport.text(json, "cipherSuite"),
                BackupJsonSupport.integer(json, "schemaVersion"),
                BackupJsonSupport.integer(json, "keyVersion"),
                BackupJsonSupport.integer(json, "chunkSize"),
                BackupJsonSupport.integer(json, "chunkCount"),
                BackupJsonSupport.longValue(json, "plaintextBytes"),
                BackupJsonSupport.longValue(json, "ciphertextBytes"),
                BackupJsonSupport.text(json, "contentSha256"), scope,
                BackupJsonSupport.text(json, "createdAt"),
                BackupJsonSupport.text(json, "deviceLabel"));
    }

    public Map<String, Object> toJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("containerFormat", containerFormat == null ? CONTAINER_FORMAT : containerFormat);
        json.put("cipherSuite", cipherSuite == null ? CIPHER_SUITE : cipherSuite);
        json.put("schemaVersion", schemaVersion);
        json.put("keyVersion", keyVersion);
        json.put("chunkSize", chunkSize);
        json.put("chunkCount", chunkCount);
        json.put("plaintextBytes", plaintextBytes);
        json.put("ciphertextBytes", ciphertextBytes);
        json.put("contentSha256", contentSha256);
        json.put("scope", scope.toPublicJson());
        json.put("createdAt", createdAt);
        json.put("deviceLabel", deviceLabel == null ? "" : deviceLabel);
        return json;
    }
}

