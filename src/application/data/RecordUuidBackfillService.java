package application.data;

import intelligence.JsonText;
import storage.Database;
import storage.StorageException;
import util.AppLog;
import util.SimpleJson;
import util.StoragePaths;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 旧 {@code training_record.uuid} 回填的备份与隔离演练服务（3.3 硬化 A）。
 *
 * <p>安全边界：</p>
 * <ul>
 *   <li>{@link #rehearse()} 先用 {@code VACUUM INTO} 生成一致性备份，再复制到临时库演练；
 *       演练只改临时库，<strong>不动真实库</strong>；</li>
 *   <li>演练后校验“无 NULL/空 UUID、UUID 唯一、行数不变、user_version 不变”；</li>
 *   <li>{@link #execute(Rehearsal)} 必须复核 rehearsalId/备份存在/校验和/缺行数，
 *       通过后才在单事务内回填真实库；失败回滚并保留备份；</li>
 *   <li>旧 {@code TrainingSessionStorage.backfillMissingRecordUuids()} 保留兼容，但工具/脚本走本服务。</li>
 * </ul>
 */
public final class RecordUuidBackfillService {

    public static final String TABLE = "training_record";
    public static final String UUID_COLUMN = "uuid";
    public static final String BACKUP_SUBDIR = "backfill";

    private static final DateTimeFormatter BACKUP_TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final int SHORT_ID_CHARS = 8;

    /** 演练报告：missingRows 是演练前真实库的缺行数（execute 用它复核）。 */
    public record Rehearsal(String rehearsalId, int missingRows, Path backup, Path rehearsalDb,
                            String checksum, String detailJson) {
        public Rehearsal {
            rehearsalId = rehearsalId == null ? "" : rehearsalId.trim();
            backup = backup == null ? null : backup.toAbsolutePath().normalize();
            rehearsalDb = rehearsalDb == null ? null : rehearsalDb.toAbsolutePath().normalize();
            checksum = checksum == null ? "" : checksum.trim();
            detailJson = detailJson == null ? "{}" : detailJson;
        }

        public boolean valid() {
            return !rehearsalId.isBlank() && missingRows >= 0 && backup != null && !checksum.isBlank();
        }
    }

    public record Result(int updated, Path backup, String checksum) {
        public Result {
            backup = backup == null ? null : backup.toAbsolutePath().normalize();
            checksum = checksum == null ? "" : checksum;
        }
    }

    /** 演练：备份真实库 → 备份副本回填 → 校验；真实库保持不变。 */
    public Rehearsal rehearse() {
        Database.initialize();
        Path backupDir = StoragePaths.backupDir().resolve(BACKUP_SUBDIR);
        String rehearsalId = UUID.randomUUID().toString();
        try {
            Files.createDirectories(backupDir);
        } catch (IOException e) {
            throw new StorageException("创建回填演练目录失败：" + backupDir, e);
        }
        String shortId = rehearsalId.replace("-", "");
        shortId = shortId.length() > SHORT_ID_CHARS ? shortId.substring(0, SHORT_ID_CHARS) : shortId;
        Path backup = backupDir.resolve("fitness_analyzer-backfill-"
                + BACKUP_TS.format(java.time.LocalDateTime.now()) + "-" + shortId + ".db");
        vacuumInto(backup);
        if (!Files.isRegularFile(backup)) {
            throw new StorageException("备份未生成：" + backup);
        }
        Path rehearsalDb = backupDir.resolve("rehearsal-" + rehearsalId + ".db");
        try {
            Files.copy(backup, rehearsalDb, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new StorageException("复制演练临时库失败：" + rehearsalDb, e);
        }
        String checksum = sha256File(backup);
        int schemaVersion;
        int totalRows;
        int missingRows;
        boolean previousAutoCommit;
        try (Connection connection = open(rehearsalDb)) {
            schemaVersion = schemaVersion(connection);
            totalRows = count(connection, "SELECT COUNT(*) FROM " + TABLE);
            missingRows = missingRecords(connection);
            previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            int resolved;
            int remaining;
            int afterTotal;
            long distinct;
            int afterVersion;
            try {
                resolved = assignMissingUuids(connection);
                remaining = missingRecords(connection);
                afterTotal = count(connection, "SELECT COUNT(*) FROM " + TABLE);
                distinct = count(connection, "SELECT COUNT(DISTINCT uuid) FROM " + TABLE
                        + " WHERE uuid IS NOT NULL AND uuid<>''");
                afterVersion = schemaVersion(connection);
                if (remaining != 0 || afterTotal != totalRows || distinct != totalRows
                        || afterVersion != schemaVersion || resolved != missingRows) {
                    throw new StorageException("回填演练校验失败：remaining=" + remaining
                            + ", totalBefore=" + totalRows + ", totalAfter=" + afterTotal
                            + ", distinct=" + distinct + ", schemaBefore=" + schemaVersion
                            + ", schemaAfter=" + afterVersion);
                }
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                rollbackQuietly(connection);
                throw e;
            } finally {
                try {
                    connection.setAutoCommit(previousAutoCommit);
                } catch (SQLException ignored) {
                    // 连接即将关闭，恢复失败不覆盖原始异常
                }
            }
        } catch (StorageException e) {
            throw e;
        } catch (SQLException e) {
            throw new StorageException("回填演练失败：" + rehearsalDb, e);
        }
        String detailJson = JsonText.object()
                .field("rehearsalId", JsonText.quote(rehearsalId))
                .field("mode", JsonText.quote("REHEARSE"))
                .field("missingRows", Integer.toString(missingRows))
                .field("resolvedRows", Integer.toString(missingRows))
                .field("totalRows", Integer.toString(totalRows))
                .field("schemaVersion", Integer.toString(schemaVersion))
                .field("validated", JsonText.bool(true))
                .field("backupSha256", JsonText.quote(checksum))
                .field("backup", JsonText.quote(backup.toString()))
                .field("rehearsalDb", JsonText.quote(rehearsalDb.toString()))
                .field("createdAt", JsonText.quote(Instant.now().toString()))
                .build();
        return new Rehearsal(rehearsalId, missingRows, backup, rehearsalDb, checksum, detailJson);
    }

    /**
     * 复核演练结果后，在单事务内回填真实库；任一复核失败直接拒绝，绝不写真实库。
     */
    public Result execute(Rehearsal rehearsal) {
        if (rehearsal == null || !rehearsal.valid()) {
            throw new StorageException("演练报告无效，拒绝执行真实回填");
        }
        Path backup = rehearsal.backup();
        if (!Files.isRegularFile(backup)) {
            throw new StorageException("演练备份不存在，拒绝执行：" + backup);
        }
        String actualChecksum = sha256File(backup);
        if (!actualChecksum.equalsIgnoreCase(rehearsal.checksum())) {
            throw new StorageException("演练备份校验和不一致，拒绝执行：" + backup);
        }
        Map<String, Object> detail = parseDetail(rehearsal.detailJson());
        verifyDetail(rehearsal, detail);
        Integer rehearsalSchema = detailSchemaVersion(detail);
        Database.initialize();
        int currentSchema;
        int currentMissing;
        try (Connection connection = Database.getConnection()) {
            currentSchema = schemaVersion(connection);
            currentMissing = missingRecords(connection);
        } catch (SQLException e) {
            throw new StorageException("复核真实库失败", e);
        }
        if (rehearsalSchema != null && rehearsalSchema != currentSchema) {
            throw new StorageException("数据库结构在演练后发生变化（" + rehearsalSchema
                    + " -> " + currentSchema + "），拒绝执行");
        }
        if (currentMissing != rehearsal.missingRows()) {
            throw new StorageException("真实库缺行数与演练不一致（当前 " + currentMissing
                    + "，演练 " + rehearsal.missingRows() + "），拒绝执行");
        }
        int updated = Database.inTransaction(connection -> {
            int before = count(connection, "SELECT COUNT(*) FROM " + TABLE);
            int resolved = assignMissingUuids(connection);
            int remaining = missingRecords(connection);
            int after = count(connection, "SELECT COUNT(*) FROM " + TABLE);
            long distinct = count(connection, "SELECT COUNT(DISTINCT uuid) FROM " + TABLE
                    + " WHERE uuid IS NOT NULL AND uuid<>''");
            if (resolved != rehearsal.missingRows() || remaining != 0 || before != after
                    || distinct != after) {
                throw new StorageException("真实库回填校验失败：resolved=" + resolved
                        + ", remaining=" + remaining + ", total=" + after + ", distinct=" + distinct);
            }
            return resolved;
        }, "回填训练记录 UUID 失败");
        AppLog.info("训练记录 UUID 回填完成：" + updated + " 行，备份 " + backup);
        return new Result(updated, backup, rehearsal.checksum());
    }

    /** 生成一致性备份（VACUUM INTO，不复制 WAL 中的半页）。 */
    private static void vacuumInto(Path backup) {
        String target = backup.toAbsolutePath().toString().replace('\\', '/').replace("'", "''");
        try (Connection connection = Database.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("VACUUM INTO '" + target + "'");
        } catch (SQLException e) {
            throw new StorageException("生成回填备份失败：" + backup, e);
        }
    }

    /** 只更新缺失 UUID 的行，不提交事务；由调用方决定 commit/rollback。返回更新行数。 */
    private static int assignMissingUuids(Connection connection) throws SQLException {
        List<Integer> ids = new ArrayList<>();
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(
                     "SELECT id FROM " + TABLE + " WHERE " + UUID_COLUMN + " IS NULL OR "
                             + UUID_COLUMN + " = '' ORDER BY id")) {
            while (rs.next()) {
                ids.add(rs.getInt(1));
            }
        }
        if (ids.isEmpty()) {
            return 0;
        }
        int updated = 0;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE " + TABLE + " SET " + UUID_COLUMN + "=? WHERE id=? AND ("
                        + UUID_COLUMN + " IS NULL OR " + UUID_COLUMN + " = '')")) {
            for (int id : ids) {
                ps.setString(1, UUID.randomUUID().toString());
                ps.setInt(2, id);
                updated += ps.executeUpdate();
            }
        }
        return updated;
    }

    private static Connection open(Path database) throws SQLException {
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException e) {
            throw new StorageException("SQLite JDBC 驱动未找到", e);
        }
        Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + database.toAbsolutePath().toString().replace('\\', '/'));
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA busy_timeout = 5000");
        }
        return connection;
    }

    private static void rollbackQuietly(Connection connection) {
        try {
            connection.rollback();
        } catch (SQLException e) {
            AppLog.warn("回填演练回滚失败：" + e.getMessage());
        }
    }

    private static int missingRecords(Connection connection) throws SQLException {
        return count(connection, "SELECT COUNT(*) FROM " + TABLE + " WHERE " + UUID_COLUMN
                + " IS NULL OR " + UUID_COLUMN + " = ''");
    }

    private static int count(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private static int schemaVersion(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA user_version")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    /** 演练详情必须自洽：不匹配的 rehearsalId/校验和/缺行数/validated=false 一律拒绝。 */
    private static void verifyDetail(Rehearsal rehearsal, Map<String, Object> detail) {
        if (detail == null) {
            throw new StorageException("演练详情 JSON 损坏，拒绝执行");
        }
        Object rehearsalId = detail.get("rehearsalId");
        if (rehearsalId instanceof String value && !value.equals(rehearsal.rehearsalId())) {
            throw new StorageException("演练详情 rehearsalId 与报告不一致，拒绝执行");
        }
        Object validated = detail.get("validated");
        if (Boolean.FALSE.equals(validated)) {
            throw new StorageException("演练未通过校验（validated=false），拒绝执行");
        }
        Object checksum = detail.get("backupSha256");
        if (checksum instanceof String value && !value.isBlank()
                && !value.equalsIgnoreCase(rehearsal.checksum())) {
            throw new StorageException("演练详情校验和与报告不一致，拒绝执行");
        }
        Object missingRows = detail.get("missingRows");
        if (missingRows instanceof Number number && number.intValue() != rehearsal.missingRows()) {
            throw new StorageException("演练详情缺行数与报告不一致，拒绝执行");
        }
    }

    private static Map<String, Object> parseDetail(String detailJson) {
        if (detailJson == null || detailJson.isBlank()) {
            return Map.of();
        }
        try {
            Object parsed = SimpleJson.parse(detailJson);
            if (parsed instanceof Map<?, ?> map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> values = (Map<String, Object>) map;
                return values;
            }
        } catch (RuntimeException ignored) {
            // 详情损坏在 verifyDetail 统一拒绝
        }
        return null;
    }

    private static Integer detailSchemaVersion(Map<String, Object> detail) {
        if (detail == null) {
            return null;
        }
        Object value = detail.get("schemaVersion");
        return value instanceof Number number ? number.intValue() : null;
    }

    private static String sha256File(Path file) {
        try (InputStream input = Files.newInputStream(file);
             DigestInputStream digestInput = new DigestInputStream(input,
                     MessageDigest.getInstance("SHA-256"))) {
            byte[] buffer = new byte[64 * 1024];
            while (digestInput.read(buffer) >= 0) {
                // 读到 EOF
            }
            return HexFormat.of().formatHex(digestInput.getMessageDigest().digest());
        } catch (IOException | java.security.NoSuchAlgorithmException e) {
            throw new StorageException("计算备份校验和失败：" + file, e);
        }
    }

    /** 测试/工具辅助：缺少 UUID 的行数（只读）。 */
    public int missingRowCount() {
        Database.initialize();
        try (Connection connection = Database.getConnection()) {
            return missingRecords(connection);
        } catch (SQLException e) {
            throw new StorageException("读取缺失 UUID 行数失败", e);
        }
    }

    /** 测试/工具辅助：校验和计算口径与 execute 一致。 */
    public static String checksumOf(Path file) {
        return sha256File(file);
    }
}
