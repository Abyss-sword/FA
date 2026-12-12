package application.backup;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import storage.Database;
import storage.migration.MigrationResult;
import storage.migration.MigrationRunner;

/**
 * 独立备份完整性校验（3.5-A）。
 *
 * <p>不信任容器头/清单：重新计算数据库哈希、检查 SQLite 完整性与外键、核对 Schema
 * 兼容性；旧 Schema 在暂存副本上做真实迁移演练，演练通过才产出可恢复数据库。
 * 不支持的新 Schema 明确拒绝，绝不尝试降级。</p>
 */
public final class BackupIntegrityVerifier {

    /** 允许恢复的最低业务 Schema（MigrationRunner 支持下限）。 */
    public static final int MIN_SUPPORTED_SCHEMA = 7;
    /** 允许恢复的最高业务 Schema（当前应用）。 */
    public static final int MAX_SUPPORTED_SCHEMA = Database.SCHEMA_VERSION;

    private static final int BUFFER = 64 * 1024;

    /** 校验结果；preparedDatabase 是可直接复制进新工作区的数据库。 */
    public record Verification(BackupArchiveCodec.ExtractedBackup extracted,
                               int backupSchemaVersion, int currentSchemaVersion,
                               boolean requiresMigration, Path preparedDatabase,
                               Map<String, Long> tableCounts, List<String> warnings,
                               long totalBytes) {
    }

    public Verification verify(BackupArchiveCodec.ExtractedBackup extracted,
                               BackupProgressListener listener, CancellationToken cancellation) {
        if (extracted == null) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "备份内容为空");
        }
        BackupProgressListener progress = listener == null ? BackupProgressListener.NOOP : listener;
        CancellationToken cancel = cancellation == null ? CancellationToken.never() : cancellation;
        BackupManifest manifest = extracted.manifest();
        Path database = extracted.databaseFile();
        if (!Files.isRegularFile(database, LinkOption.NOFOLLOW_LINKS)) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "备份数据库缺失");
        }
        progress.onStage(BackupStage.VERIFY, "校验备份数据库");
        long totalBytes = 0;
        int photoCount = 0;
        boolean photoKey = false;
        for (BackupFileEntry entry : manifest.entries()) {
            totalBytes += entry.sizeBytes();
            if (entry.kind() == BackupFileEntry.Kind.PHOTO) {
                photoCount++;
                if (!entry.path().startsWith("files/photos/vault/")) {
                    throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "照片条目路径非法");
                }
            } else if (entry.kind() == BackupFileEntry.Kind.PHOTO_KEY) {
                photoKey = true;
                if (!"files/secrets/photo.key".equals(entry.path())) {
                    throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "照片密钥条目路径非法");
                }
            } else if (entry.kind() == BackupFileEntry.Kind.DATABASE) {
                if (!"database/fitness_analyzer.db".equals(entry.path())) {
                    throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "数据库条目路径非法");
                }
            } else {
                throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "未知备份条目类型");
            }
        }
        if (!manifest.scope().photos() && (photoCount > 0 || photoKey)) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "照片范围与条目不一致");
        }
        List<String> warnings = new ArrayList<>();
        if (manifest.scope().photos() && photoCount > 0 && !photoKey) {
            warnings.add("PHOTO_KEY_MISSING：备份不含照片密钥，恢复后照片可能无法解密");
        }
        if (manifest.deviceLabel() != null && manifest.deviceLabel().startsWith("legacy-zip")) {
            warnings.add("LEGACY_ZIP：旧版 ZIP 导入，元数据不完整");
        }
        String hash = hashFile(database);
        if (!hash.equals(manifest.databaseSha256())) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "备份数据库哈希不一致");
        }
        cancel.throwIfCancelled();
        int schema = userVersion(database);
        if (schema != manifest.schemaVersion()) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "备份 Schema 与清单不一致");
        }
        verifySqlite(database);
        Map<String, Long> counts = readTableCounts(database);
        if (schema > MAX_SUPPORTED_SCHEMA) {
            throw new BackupException(BackupException.Code.SCHEMA_TOO_NEW,
                    "备份由更新版本创建（v" + schema + "），当前仅支持 v" + MAX_SUPPORTED_SCHEMA);
        }
        if (schema < MIN_SUPPORTED_SCHEMA) {
            throw new BackupException(BackupException.Code.SCHEMA_TOO_OLD,
                    "备份 Schema v" + schema + " 过旧，当前最低支持 v" + MIN_SUPPORTED_SCHEMA);
        }
        Path prepared = database;
        boolean requiresMigration = schema < MAX_SUPPORTED_SCHEMA;
        if (requiresMigration) {
            progress.onStage(BackupStage.VERIFY, "演练旧 Schema 迁移");
            prepared = rehearseMigration(database, schema);
            counts = readTableCounts(prepared);
            warnings.add("SCHEMA_MIGRATION：恢复时将执行 v" + schema + " → v"
                    + MAX_SUPPORTED_SCHEMA + " 迁移");
        }
        return new Verification(extracted, schema, MAX_SUPPORTED_SCHEMA, requiresMigration,
                prepared, Map.copyOf(new LinkedHashMap<>(counts)), List.copyOf(warnings),
                totalBytes);
    }

    private static Path rehearseMigration(Path database, int fromSchema) {
        Path rehearsal = database.resolveSibling("migration-rehearsal-" + java.util.UUID.randomUUID()
                + ".db");
        try {
            Files.copy(database, rehearsal, StandardCopyOption.REPLACE_EXISTING);
            try (Connection connection = DriverManager.getConnection(
                    "jdbc:sqlite:" + rehearsal.toAbsolutePath().toString().replace('\\', '/'))) {
                MigrationResult result = MigrationRunner.run(connection);
                if (!result.migrated() && result.toVersion() != MAX_SUPPORTED_SCHEMA) {
                    throw new BackupException(BackupException.Code.MIGRATION_REHEARSAL_FAILED,
                            "迁移演练未达到当前 Schema");
                }
            }
            int migrated = userVersion(rehearsal);
            if (migrated != MAX_SUPPORTED_SCHEMA) {
                throw new BackupException(BackupException.Code.MIGRATION_REHEARSAL_FAILED,
                        "迁移演练结果 Schema 不一致（v" + fromSchema + " → v" + migrated + "）");
            }
            verifySqlite(rehearsal);
            return rehearsal;
        } catch (BackupException e) {
            deleteQuietly(rehearsal);
            throw e;
        } catch (Exception e) {
            deleteQuietly(rehearsal);
            throw new BackupException(BackupException.Code.MIGRATION_REHEARSAL_FAILED,
                    "旧 Schema 迁移演练失败", e);
        }
    }

    static void verifySqlite(Path database) {
        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + database.toAbsolutePath().toString().replace('\\', '/'));
             Statement statement = connection.createStatement()) {
            try (ResultSet result = statement.executeQuery("PRAGMA integrity_check")) {
                List<String> problems = new ArrayList<>();
                while (result.next()) {
                    String value = result.getString(1);
                    if (value != null && !"ok".equalsIgnoreCase(value)) {
                        problems.add(value);
                    }
                }
                if (!problems.isEmpty()) {
                    throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "备份数据库完整性检查失败");
                }
            }
            try (ResultSet result = statement.executeQuery("PRAGMA foreign_key_check")) {
                if (result.next()) {
                    throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "备份数据库外键检查失败");
                }
            }
        } catch (BackupException e) {
            throw e;
        } catch (SQLException e) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "读取备份数据库失败", e);
        }
    }

    static int userVersion(Path database) {
        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + database.toAbsolutePath().toString().replace('\\', '/'));
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("PRAGMA user_version")) {
            return result.next() ? result.getInt(1) : 0;
        } catch (SQLException e) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "读取备份 Schema 失败", e);
        }
    }

    static Map<String, Long> readTableCounts(Path database) {
        Map<String, Long> counts = new LinkedHashMap<>();
        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + database.toAbsolutePath().toString().replace('\\', '/'));
             Statement statement = connection.createStatement()) {
            List<String> tables = new ArrayList<>();
            try (ResultSet result = statement.executeQuery(
                    "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' "
                            + "ORDER BY name")) {
                while (result.next()) {
                    tables.add(result.getString(1));
                }
            }
            for (String table : tables) {
                try (Statement count = connection.createStatement();
                     ResultSet result = count.executeQuery("SELECT COUNT(*) FROM \"" 
                             + table.replace("\"", "\"\"") + "\"")) {
                    counts.put(table, result.next() ? result.getLong(1) : 0L);
                }
            }
            return counts;
        } catch (SQLException e) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "读取备份表行数失败", e);
        }
    }

    static String hashFile(Path file) {
        try (InputStream input = Files.newInputStream(file)) {
            MessageDigest digest = BackupSnapshotService.sha256();
            byte[] buffer = new byte[BUFFER];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if (read > 0) digest.update(buffer, 0, read);
            }
            return BackupSnapshotService.hex(digest.digest());
        } catch (IOException e) {
            throw new BackupException(BackupException.Code.IO_FAILURE, "读取备份文件失败", e);
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 清理失败不影响失败语义
        }
    }
}

