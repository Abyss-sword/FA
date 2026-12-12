package storage.migration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import storage.StorageException;
import util.AppLog;
import util.StoragePaths;

/**
 * 版本化数据库迁移执行器（M2 DB-01）。
 *
 * <p>执行流程（每个待应用版本）：</p>
 * <ol>
 *   <li>用 {@code VACUUM INTO} 做一致性快照（SQLite backup 语义，不复制活动 WAL），
 *       写入 {@code <数据目录>/backup/migrations/pre-vN-*.db}；失败时退回
 *       {@code wal_checkpoint(TRUNCATE) + 文件复制}，两者都失败则中止，绝不无备份迁移；</li>
 *   <li>把快照复制成临时演练库，在演练库上执行同一迁移并校验；
 *       演练失败时直接抛异常，真实库完全不动；</li>
 *   <li>在真实库上开启事务执行迁移，写 PRAGMA user_version 与 migration_log，
 *       事务内再跑一次 {@link MigrationVerifier} 校验，全部通过才提交；</li>
 *   <li>任一步失败：回滚真实库、保留迁移前备份、写一条 FAILED 日志并抛 {@link StorageException}。</li>
 * </ol>
 *
 * <p>v1–v7 仍由 {@code storage.Database} 的内联迁移处理；本类只处理 v8 及以后。</p>
 */
public final class MigrationRunner {

    /** 迁移前快照文件名前缀（例如 pre-v8-20261129-221500-123.db）。 */
    public static final String BACKUP_PREFIX = "pre-v";

    /** 迁移备份保留数量（成功迁移后轮换；失败迁移的备份不删除）。 */
    // RC3：v7→v18 一次链路需要 11 个 pre-vN 备份；保留 20 个避免把最早的 pre-v8 清掉。
    public static final int DEFAULT_BACKUP_KEEP = 20;

    /** migration_log 建表 SQL；V8 迁移、失败记录与正常记录共用同一份 DDL。 */
    static final String CREATE_MIGRATION_LOG_SQL = """
            CREATE TABLE IF NOT EXISTS migration_log (
                version INTEGER PRIMARY KEY,
                name TEXT,
                applied_at TIMESTAMP,
                status TEXT,
                report_json TEXT
            )
            """;

    private static final int MIN_SUPPORTED_VERSION = 7;
    private static final DateTimeFormatter BACKUP_TS =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");
    /** SQL 单引号字符码；避免源码里散落转义字面量。 */
    private static final char SINGLE_QUOTE = (char) 39;
    private static final Object LOCK = new Object();

    private MigrationRunner() {
    }

    /** 使用内置注册表运行迁移；数据库已是最新版本时返回空步骤结果。 */
    public static MigrationResult run(Connection connection) {
        return run(connection, Migrations.all());
    }

    /**
     * 用给定迁移列表运行迁移（测试可注入失败迁移；后续工作包也可显式传入）。
     *
     * @param connection 自动提交的 SQLite 连接，user_version 必须 >= 7
     * @param migrations 迁移列表；内部按版本排序并校验版本从当前版本 +1 起连续
     */
    public static MigrationResult run(Connection connection, List<Migration> migrations) {
        if (connection == null) {
            throw new IllegalArgumentException("数据库连接不能为 null");
        }
        if (migrations == null) {
            throw new IllegalArgumentException("迁移列表不能为 null");
        }
        ensureDriver();
        synchronized (LOCK) {
            try {
                return runLocked(connection, migrations);
            } catch (SQLException e) {
                throw new StorageException("数据库迁移失败：" + e.getMessage(), e);
            }
        }
    }

    private static MigrationResult runLocked(Connection connection, List<Migration> migrations)
            throws SQLException {
        if (!connection.getAutoCommit()) {
            throw new StorageException("迁移需要自动提交（autocommit=true）的数据库连接");
        }
        int current = MigrationVerifier.readUserVersion(connection);
        if (current < MIN_SUPPORTED_VERSION) {
            throw new StorageException("数据库版本 v" + current + " 低于 MigrationRunner 支持的最低版本 v"
                    + MIN_SUPPORTED_VERSION + "，请先完成 v1–v7 内联迁移");
        }
        List<Migration> sorted = new ArrayList<>(migrations);
        sorted.sort(Comparator.comparingInt(Migration::version));
        validateRegistry(sorted);
        List<Migration> pending = new ArrayList<>();
        for (Migration migration : sorted) {
            if (migration.version() > current) {
                pending.add(migration);
            }
        }
        if (pending.isEmpty()) {
            return new MigrationResult(current, current, List.of());
        }
        int expected = current + 1;
        for (Migration migration : pending) {
            if (migration.version() != expected) {
                throw new StorageException("迁移版本不连续：期望 v" + expected
                        + "，注册表提供 v" + migration.version());
            }
            expected++;
        }
        createMigrationLogTable(connection);
        List<MigrationResult.Step> steps = new ArrayList<>();
        int versionBefore = current;
        for (Migration migration : pending) {
            MigrationReport.Capture before = MigrationReport.capture(connection);
            Path backup = createBackup(connection, migration);
            int backupVersion = readBackupUserVersion(backup);
            if (backupVersion != versionBefore) {
                throw new StorageException("迁移备份校验失败：备份 user_version=" + backupVersion
                        + "，期望 " + versionBefore + "；已中止，真实库未修改。备份：" + backup);
            }
            MigrationVerifier.OrphanBaseline orphanBaseline = readOrphanBaseline(backup);
            rehearse(migration, backup, orphanBaseline);
            for (String warning : MigrationVerifier.toleratedOrphanWarnings(orphanBaseline)) {
                AppLog.warn(warning);
            }
            MigrationReport report = applyToRealDatabase(connection, migration, versionBefore, before,
                    backup, orphanBaseline);
            steps.add(new MigrationResult.Step(migration.version(), migration.name(), backup.toString(),
                    report.toJson()));
            versionBefore = migration.version();
            AppLog.info("数据库迁移完成：v" + migration.version() + " " + migration.name()
                    + "（迁移前备份：" + backup + "）");
        }
        // 成功迁移后轮换旧备份（失败路径不会到达这里，失败备份必须保留）。
        pruneOldBackups(StoragePaths.migrationBackupDir(), DEFAULT_BACKUP_KEEP);
        return new MigrationResult(current, versionBefore, steps);
    }

    /** 从 `pre-vN-yyyyMMdd-HHmmss-SSS.db` 提取时间戳；无法解析时回退文件名，保证排序确定。 */
    private static String backupTimestamp(Path path) {
        String name = path.getFileName().toString();
        int marker = name.indexOf("-", "pre-v".length());
        if (marker > 0 && name.length() >= marker + 20) {
            String candidate = name.substring(marker + 1, Math.min(marker + 20, name.length()));
            if (candidate.matches("\\d{8}-\\d{6}-\\d{3}")) {
                return candidate;
            }
        }
        return "00000000-000000-000";
    }

    /**
     * 轮换迁移前备份：保留文件名最新的 {@code keep} 份 {@code pre-v*.db}，删除更旧的；
     * 演练临时文件（*-rehearsal.db）与非迁移备份文件不动。
     *
     * @param directory 迁移备份目录（不存在时不做任何事）
     * @param keep      保留数量，&lt;=0 时按 1 处理
     */
    public static void pruneOldBackups(Path directory, int keep) {
        if (directory == null || !Files.isDirectory(directory)) {
            return;
        }
        int retain = Math.max(1, keep);
        List<Path> backups = new ArrayList<>();
        try (var stream = Files.list(directory)) {
            stream.filter(Files::isRegularFile)
                    .filter(path -> {
                        String name = path.getFileName().toString();
                        return name.startsWith(BACKUP_PREFIX) && name.endsWith(".db")
                                && !name.contains("-rehearsal");
                    })
                    .forEach(backups::add);
        } catch (IOException e) {
            AppLog.warn("读取迁移备份目录失败，跳过轮换：" + e.getMessage());
            return;
        }
        // 按文件名内嵌的时间戳排序，不能用纯字典序：pre-v10/pre-v11 会排到 pre-v8/pre-v9 之后。
        backups.sort(Comparator.comparing(MigrationRunner::backupTimestamp)
                .thenComparing(path -> path.getFileName().toString()));
        int removeCount = backups.size() - retain;
        for (int i = 0; i < removeCount; i++) {
            Path old = backups.get(i);
            try {
                Files.deleteIfExists(old);
                AppLog.info("已轮换旧迁移备份：" + old.getFileName());
            } catch (IOException e) {
                AppLog.warn("删除旧迁移备份失败：" + old + " - " + e.getMessage());
            }
        }
    }

    private static void validateRegistry(List<Migration> migrations) {
        int previous = 0;
        for (Migration migration : migrations) {
            if (migration == null) {
                throw new StorageException("迁移注册表包含 null");
            }
            if (migration.version() < MigrationVerifier.FIRST_MIGRATION_VERSION) {
                throw new StorageException("迁移 v" + migration.version()
                        + " 属于 v1–v7 内联迁移范围，不能交给 MigrationRunner");
            }
            if (migration.name() == null || migration.name().isBlank()) {
                throw new StorageException("迁移 v" + migration.version() + " 缺少名称");
            }
            if (migration.version() == previous) {
                throw new StorageException("迁移版本重复：v" + previous);
            }
            previous = migration.version();
        }
    }

    /** 迁移前一致性快照：优先 SQLite 的 VACUUM INTO，失败才退回 checkpoint + 文件复制。 */
    private static Path createBackup(Connection connection, Migration migration) {
        Path directory = StoragePaths.migrationBackupDir();
        try {
            Files.createDirectories(directory);
        } catch (IOException e) {
            throw new StorageException("创建迁移备份目录失败：" + directory, e);
        }
        String base = BACKUP_PREFIX + migration.version() + "-"
                + LocalDateTime.now().format(BACKUP_TS);
        Path target = uniqueFile(directory, base, ".db");
        try {
            vacuumInto(connection, target);
        } catch (SQLException e) {
            AppLog.warn("迁移备份 VACUUM INTO 失败，改用 checkpoint + 文件复制：" + e.getMessage());
            checkpointAndCopy(connection, target, e);
        }
        try {
            if (!Files.isRegularFile(target) || Files.size(target) <= 0L) {
                throw new StorageException("迁移前备份未生成：" + target);
            }
        } catch (IOException e) {
            throw new StorageException("校验迁移前备份失败：" + target, e);
        }
        return target;
    }

    private static void vacuumInto(Connection connection, Path target) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("VACUUM INTO " + quotedPath(target));
        }
    }

    private static String quotedPath(Path path) {
        String text = path.toAbsolutePath().toString();
        String escaped = text.replace(String.valueOf(SINGLE_QUOTE),
                String.valueOf(SINGLE_QUOTE) + SINGLE_QUOTE);
        return SINGLE_QUOTE + escaped + SINGLE_QUOTE;
    }

    /** VACUUM INTO 不可用时的安全退路：先 checkpoint 把 WAL 并回主库，再复制主库文件。 */
    private static void checkpointAndCopy(Connection connection, Path target, SQLException cause) {
        try {
            if (!checkpointWal(connection)) {
                throw new StorageException("迁移前备份失败：WAL checkpoint 未成功，已中止"
                        + "（绝不复制缺少 WAL 的数据库）。原始错误：" + cause.getMessage(), cause);
            }
            String databaseFile = mainDatabaseFile(connection);
            if (databaseFile == null || databaseFile.isBlank()) {
                throw new StorageException("迁移前备份失败：无法确定主数据库文件路径", cause);
            }
            Files.copy(Path.of(databaseFile), target, StandardCopyOption.COPY_ATTRIBUTES);
        } catch (IOException e) {
            throw new StorageException("迁移前备份失败：复制数据库文件失败 " + target, e);
        } catch (SQLException e) {
            throw new StorageException("迁移前备份失败：checkpoint 执行失败", e);
        }
    }

    private static boolean checkpointWal(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
            if (!rs.next()) {
                return false;
            }
            return rs.getInt(1) == 0;
        }
    }

    private static String mainDatabaseFile(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA database_list")) {
            while (rs.next()) {
                if ("main".equalsIgnoreCase(rs.getString("name"))) {
                    return rs.getString("file");
                }
            }
        }
        return null;
    }

    private static Path uniqueFile(Path directory, String base, String suffix) {
        Path candidate = directory.resolve(base + suffix);
        int counter = 1;
        while (Files.exists(candidate)) {
            candidate = directory.resolve(base + "-" + counter + suffix);
            counter++;
        }
        return candidate;
    }

    private static int readBackupUserVersion(Path backup) {
        try (Connection connection = DriverManager.getConnection(jdbcUrl(backup))) {
            return MigrationVerifier.readUserVersion(connection);
        } catch (SQLException e) {
            throw new StorageException("读取迁移备份版本失败：" + backup, e);
        }
    }

    /** 在迁移前快照上采集孤儿基线：既有孤儿放行并写告警，迁移新增的孤儿仍然失败。 */
    private static MigrationVerifier.OrphanBaseline readOrphanBaseline(Path backup) {
        try (Connection connection = DriverManager.getConnection(jdbcUrl(backup))) {
            return MigrationVerifier.captureOrphanBaseline(connection);
        } catch (SQLException e) {
            throw new StorageException("读取迁移前孤儿基线失败：" + backup, e);
        }
    }

    /** 在临时复制库上演练迁移并校验；失败直接抛异常，真实库完全不动。 */
    private static void rehearse(Migration migration, Path backup,
                                 MigrationVerifier.OrphanBaseline orphanBaseline) {
        Path rehearsal = backup.resolveSibling(backup.getFileName() + "-rehearsal.db");
        try {
            Files.copy(backup, rehearsal, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new StorageException("准备迁移演练库失败：" + rehearsal, e);
        }
        try (Connection connection = DriverManager.getConnection(jdbcUrl(rehearsal))) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA foreign_keys = ON");
                statement.execute("PRAGMA busy_timeout = 5000");
                statement.execute("PRAGMA journal_mode = DELETE");
            }
            // 演练同样在单事务内执行：与真实库路径一致，且避免 v9 等批量种子在 autocommit
            // 下逐条 fsync（实测会把演练拖慢到分钟级）。失败时回滚，真实库不受影响。
            connection.setAutoCommit(false);
            try {
                migration.apply(connection);
                try (Statement statement = connection.createStatement()) {
                    statement.execute("PRAGMA user_version = " + migration.version());
                }
                List<String> problems = MigrationVerifier.verify(connection, migration.version(), false,
                        orphanBaseline);
                if (!problems.isEmpty()) {
                    throw new StorageException("迁移演练校验未通过，真实库未修改：v" + migration.version()
                            + "：" + String.join("；", problems));
                }
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                rollbackQuietly(connection);
                if (e instanceof StorageException storageException) {
                    throw storageException;
                }
                throw new StorageException("迁移演练失败，真实库未修改：v" + migration.version()
                        + " " + migration.name(), e);
            }
        } catch (SQLException e) {
            throw new StorageException("迁移演练失败，真实库未修改：v" + migration.version(), e);
        } finally {
            deleteRehearsalFiles(rehearsal);
        }
    }

    private static void deleteRehearsalFiles(Path rehearsal) {
        deleteQuietly(rehearsal);
        deleteQuietly(Path.of(rehearsal.toString() + "-wal"));
        deleteQuietly(Path.of(rehearsal.toString() + "-shm"));
        deleteQuietly(Path.of(rehearsal.toString() + "-journal"));
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            AppLog.warn("清理迁移演练文件失败：" + path + "：" + e.getMessage());
        }
    }

    /** 真实库事务内执行迁移 + 写日志 + 校验；失败回滚并记录 FAILED。 */
    private static MigrationReport applyToRealDatabase(Connection connection, Migration migration,
                                                       int fromVersion, MigrationReport.Capture before,
                                                       Path backup,
                                                       MigrationVerifier.OrphanBaseline orphanBaseline) {
        Throwable failure = null;
        try {
            connection.setAutoCommit(false);
            migration.apply(connection);
            setUserVersion(connection, migration.version());
            Map<String, Long> details = migration instanceof MigrationDetails detailed
                    ? detailed.reportCounts(connection) : Map.of();
            List<String> extraWarnings = new ArrayList<>(migration instanceof MigrationDetails detailed
                    ? detailed.reportWarnings(connection) : List.of());
            extraWarnings.addAll(MigrationVerifier.toleratedOrphanWarnings(orphanBaseline));
            MigrationReport report = MigrationReport.finish(before, connection, fromVersion,
                    migration.version(), migration.name(), backup, details, extraWarnings);
            insertLog(connection, migration.version(), migration.name(), report.appliedAt(), "SUCCESS",
                    report.toJson());
            List<String> problems = MigrationVerifier.verify(connection, migration.version(), true,
                    orphanBaseline);
            if (!problems.isEmpty()) {
                throw new StorageException("迁移后校验未通过：" + String.join("；", problems));
            }
            connection.commit();
            return report;
        } catch (SQLException | RuntimeException e) {
            failure = e;
            rollbackQuietly(connection);
            throw new StorageException("迁移 v" + migration.version() + " 执行失败，已回滚；迁移前备份："
                    + backup, e);
        } finally {
            restoreAutoCommit(connection);
            if (failure != null) {
                recordFailure(connection, migration, failure, backup);
            }
        }
    }

    private static void setUserVersion(Connection connection, int version) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA user_version = " + version);
        }
    }

    private static void insertLog(Connection connection, int version, String name, String appliedAt,
                                  String status, String reportJson) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT OR REPLACE INTO migration_log (version, name, applied_at, status, report_json)"
                        + " VALUES (?, ?, ?, ?, ?)")) {
            insert.setInt(1, version);
            insert.setString(2, name);
            insert.setString(3, appliedAt);
            insert.setString(4, status);
            insert.setString(5, reportJson);
            insert.executeUpdate();
        }
    }

    static void createMigrationLogTable(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(CREATE_MIGRATION_LOG_SQL);
        }
    }

    private static void recordFailure(Connection connection, Migration migration, Throwable failure,
                                      Path backup) {
        try {
            createMigrationLogTable(connection);
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT OR REPLACE INTO migration_log (version, name, applied_at, status, report_json)"
                            + " VALUES (?, ?, ?, ?, ?)")) {
                insert.setInt(1, migration.version());
                insert.setString(2, migration.name());
                insert.setString(3, Instant.now().toString());
                insert.setString(4, "FAILED");
                insert.setString(5, failureReport(failure, backup));
                insert.executeUpdate();
            }
        } catch (SQLException e) {
            AppLog.error("写入迁移失败记录失败（v" + migration.version() + "）", e);
        }
    }

    private static String failureReport(Throwable failure, Path backup) {
        JsonWriter json = new JsonWriter();
        json.beginObject();
        json.name("status").value("FAILED");
        json.name("error").value(failure.getClass().getSimpleName() + ": " + failure.getMessage());
        json.name("backup").value(backup == null ? null : backup.toString());
        json.name("at").value(Instant.now().toString());
        json.endObject();
        return json.finish();
    }

    private static void rollbackQuietly(Connection connection) {
        try {
            connection.rollback();
        } catch (SQLException e) {
            AppLog.error("迁移失败回滚出错", e);
        }
    }

    private static void restoreAutoCommit(Connection connection) {
        try {
            if (!connection.getAutoCommit()) {
                connection.setAutoCommit(true);
            }
        } catch (SQLException e) {
            AppLog.error("恢复数据库自动提交失败", e);
        }
    }

    private static String jdbcUrl(Path file) {
        return "jdbc:sqlite:" + file.toAbsolutePath().toString().replace((char) 92, (char) 47);
    }

    private static void ensureDriver() {
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException e) {
            throw new StorageException("SQLite JDBC 驱动未找到，无法执行迁移", e);
        }
    }
}
