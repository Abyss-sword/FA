package application.backup;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 备份内部清单：只在加密容器内出现，包含文件哈希、表行数与来源 Schema。
 *
 * <p>不包含任何训练/饮食/身体内容，只有结构统计（表名 + 行数）和文件哈希；
 * 仍按敏感元数据处理，只存在于加密载荷中。</p>
 */
public record BackupManifest(String format, String backupId, String workspaceId, String createdAt,
                             int schemaVersion, BackupScope scope, String appVersion,
                             String deviceLabel, long databaseBytes, String databaseSha256,
                             Map<String, Long> tableCounts, List<BackupFileEntry> entries,
                             boolean photoKeyIncluded) {

    public static final String FORMAT = "FA-BACKUP-MANIFEST/1";

    public BackupManifest {
        if (!FORMAT.equals(format)) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "清单格式不支持");
        }
        if (backupId == null || backupId.isBlank() || workspaceId == null || workspaceId.isBlank()) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "清单标识为空");
        }
        if (schemaVersion < 1) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "Schema 版本非法");
        }
        if (scope == null) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "备份范围为空");
        }
        tableCounts = tableCounts == null ? Map.of() : Map.copyOf(tableCounts);
        entries = entries == null ? List.of() : List.copyOf(entries);
        if (databaseSha256 == null || !databaseSha256.matches("[0-9a-f]{64}")) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "数据库哈希非法");
        }
    }

    public Map<String, Object> toJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("format", format);
        json.put("backupId", backupId);
        json.put("workspaceId", workspaceId);
        json.put("createdAt", createdAt);
        json.put("schemaVersion", schemaVersion);
        json.put("scope", scope.toPublicJson());
        json.put("appVersion", appVersion == null ? "" : appVersion);
        json.put("deviceLabel", deviceLabel == null ? "" : deviceLabel);
        json.put("databaseBytes", databaseBytes);
        json.put("databaseSha256", databaseSha256);
        json.put("photoKeyIncluded", photoKeyIncluded);
        Map<String, Object> counts = new LinkedHashMap<>();
        tableCounts.forEach(counts::put);
        json.put("tableCounts", counts);
        List<Object> list = new ArrayList<>();
        for (BackupFileEntry item : entries) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("path", item.path());
            row.put("kind", item.kind().name());
            row.put("sizeBytes", item.sizeBytes());
            row.put("sha256", item.sha256());
            list.add(row);
        }
        json.put("entries", list);
        return json;
    }

    public String toJsonText() {
        return BackupJson.stringify(toJson());
    }

    @SuppressWarnings("unchecked")
    public static BackupManifest fromJsonText(String text) {
        Map<String, Object> json = BackupJson.parseObject(text);
        String format = BackupJsonSupport.text(json, "format");
        if (!FORMAT.equals(format)) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "清单格式不支持");
        }
        String backupId = BackupJsonSupport.text(json, "backupId");
        String workspaceId = BackupJsonSupport.text(json, "workspaceId");
        String createdAt = BackupJsonSupport.text(json, "createdAt");
        int schemaVersion = BackupJsonSupport.integer(json, "schemaVersion");
        Map<String, Object> scopeJson = BackupJsonSupport.object(json, "scope");
        BackupScope scope = BackupScope.fromPublicJson(scopeJson);
        String appVersion = BackupJsonSupport.text(json, "appVersion");
        String deviceLabel = BackupJsonSupport.text(json, "deviceLabel");
        long databaseBytes = BackupJsonSupport.longValue(json, "databaseBytes");
        String databaseSha256 = BackupJsonSupport.text(json, "databaseSha256");
        boolean photoKeyIncluded = BackupJsonSupport.bool(json, "photoKeyIncluded");
        Map<String, Long> counts = new LinkedHashMap<>();
        Map<String, Object> countsJson = BackupJsonSupport.object(json, "tableCounts");
        for (Map.Entry<String, Object> item : countsJson.entrySet()) {
            counts.put(item.getKey(), BackupJsonSupport.longValue(item.getValue()));
        }
        List<BackupFileEntry> entries = new ArrayList<>();
        for (Object raw : BackupJsonSupport.array(json, "entries")) {
            if (!(raw instanceof Map<?, ?> map)) {
                throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "清单条目类型非法");
            }
            Map<String, Object> row = (Map<String, Object>) map;
            String path = BackupJsonSupport.text(row, "path");
            String kindText = BackupJsonSupport.text(row, "kind");
            BackupFileEntry.Kind kind;
            try {
                kind = BackupFileEntry.Kind.valueOf(kindText);
            } catch (IllegalArgumentException e) {
                throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "清单条目类型未知");
            }
            entries.add(new BackupFileEntry(path, kind,
                    BackupJsonSupport.longValue(row, "sizeBytes"),
                    BackupJsonSupport.text(row, "sha256")));
        }
        return new BackupManifest(format, backupId, workspaceId, createdAt, schemaVersion, scope,
                appVersion, deviceLabel, databaseBytes, databaseSha256, counts, entries,
                photoKeyIncluded);
    }
}

