package application.identity;

import storage.Database;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * 工作区业务库校验（3.4-B A）。
 *
 * <p>只有状态为 VERIFIED 且业务库通过 integrity_check、user_version 在当前支持范围内的
 * 工作区才能被激活/切换。新建工作区会先建立空业务库并通过 integrity_check，再由首次
 * 启动的 {@code storage.Database.initialize()} 建表；建表完成后启动编排会再做一次
 * integrity_check + user_version 复核。</p>
 */
public final class WorkspaceVerification {

    public static final String DB_FILE_NAME = "fitness_analyzer.db";

    /** 校验结果；schemaVersion 为 null 表示无法读取。 */
    public record Result(boolean ok, String reason, Integer schemaVersion, String integrity) {
        static Result ok(int schemaVersion, String integrity) {
            return new Result(true, null, schemaVersion, integrity);
        }

        static Result fail(String reason) {
            return new Result(false, reason, null, null);
        }
    }

    private WorkspaceVerification() {
    }

    /**
     * 激活前校验：目录边界 + 业务库存在 + integrity_check=ok + user_version 可读且不超过当前 schema。
     *
     * <p>新工作区的空业务库 user_version=0 视为合法（首次建表由 Database.initialize 完成）。</p>
     */
    public static Result verifyForActivation(Path rootDir, Path workspaceDirectory) {
        Path directory;
        try {
            directory = WorkspacePaths.requireExistingWorkspaceDirectory(rootDir, workspaceDirectory);
        } catch (RuntimeException e) {
            return Result.fail(messageOf(e));
        }
        Path databaseFile = directory.resolve(DB_FILE_NAME);
        if (!Files.isRegularFile(databaseFile)) {
            return Result.fail("工作区业务库不存在：" + databaseFile);
        }
        String integrity;
        int schemaVersion;
        try {
            integrity = integrityCheck(databaseFile);
            schemaVersion = userVersion(databaseFile);
        } catch (SQLException e) {
            return Result.fail("读取工作区业务库失败：" + messageOf(e));
        }
        if (!"ok".equalsIgnoreCase(integrity)) {
            return Result.fail("工作区业务库完整性检查失败：" + integrity);
        }
        if (schemaVersion < 0 || schemaVersion > Database.SCHEMA_VERSION) {
            return Result.fail("工作区业务库结构版本不受支持：v" + schemaVersion
                    + "（当前支持 0.." + Database.SCHEMA_VERSION + "）");
        }
        return Result.ok(schemaVersion, integrity);
    }

    /**
     * 首次使用完成后的复核：integrity_check=ok 且 user_version 必须等于当前业务库 schema。
     * 用于 {@code Database.initialize()} 之后确认新工作区真的建表成功。
     */
    public static Result verifyAfterInitialization(Path rootDir, Path workspaceDirectory) {
        Result result = verifyForActivation(rootDir, workspaceDirectory);
        if (!result.ok()) {
            return result;
        }
        if (result.schemaVersion() == null || result.schemaVersion() != Database.SCHEMA_VERSION) {
            return Result.fail("工作区业务库 schema 版本不一致：期望 v" + Database.SCHEMA_VERSION
                    + "，实际 v" + result.schemaVersion());
        }
        return result;
    }

    /** 孤儿收养校验：必须是已建表（user_version 1..当前版本）且完整性 ok 的业务库。 */
    public static Result verifyAdoptable(Path rootDir, Path workspaceDirectory) {
        Result result = verifyForActivation(rootDir, workspaceDirectory);
        if (!result.ok()) {
            return result;
        }
        if (result.schemaVersion() == null || result.schemaVersion() < 1) {
            return Result.fail("孤儿工作区业务库尚未初始化（user_version=" +
                    (result.schemaVersion() == null ? "unknown" : result.schemaVersion()) + "）");
        }
        return result;
    }

    /**
     * 新建工作区的首次初始化：创建空业务库并做 integrity_check（不建业务表）。
     *
     * <p>空库 user_version 为 0，首次激活时由 {@code storage.Database.initialize()} 建 schema；
     * 之后启动编排会调用 {@link #verifyAfterInitialization(Path, Path)} 复核。</p>
     */
    public static int initializeEmptyWorkspace(Path workspaceDirectory) throws SQLException, java.io.IOException {
        if (workspaceDirectory == null) {
            throw new IllegalArgumentException("工作区目录不能为 null");
        }
        Path directory = workspaceDirectory.toAbsolutePath().normalize();
        Files.createDirectories(directory);
        Path databaseFile = directory.resolve(DB_FILE_NAME);
        if (Files.exists(databaseFile)) {
            throw new IllegalStateException("工作区业务库已存在，拒绝对其做首次初始化：" + databaseFile);
        }
        try (Connection connection = open(databaseFile);
             Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA journal_mode = WAL");
            String integrity = integrityCheck(connection);
            if (!"ok".equalsIgnoreCase(integrity)) {
                throw new SQLException("新建业务库完整性检查失败：" + integrity);
            }
        }
        return userVersion(databaseFile);
    }

    private static String integrityCheck(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA integrity_check")) {
            return rs.next() ? rs.getString(1) : "unknown";
        }
    }

    /** 业务库文件完整性检查。 */
    public static String integrityCheck(Path databaseFile) throws SQLException {
        try (Connection connection = open(databaseFile);
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA integrity_check")) {
            return rs.next() ? rs.getString(1) : "unknown";
        }
    }

    /** 读取业务库 PRAGMA user_version。 */
    public static int userVersion(Path databaseFile) throws SQLException {
        try (Connection connection = open(databaseFile);
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA user_version")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private static Connection open(Path databaseFile) throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:"
                + databaseFile.toAbsolutePath().normalize().toString().replace('\\', '/'));
    }

    private static String messageOf(Throwable error) {
        if (error == null) {
            return "unknown error";
        }
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }
}
