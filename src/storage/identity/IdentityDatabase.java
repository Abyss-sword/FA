package storage.identity;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * 本地身份注册数据库（{@code <数据根>/identity.db}）。
 *
 * <p>与业务数据库严格分离：本库只保存账号、工作区、绑定、设备身份、迁移记录、
 * 授权与本地审计；不保存训练/饮食/身体/照片/Agent 记忆。业务数据按工作区落在各自的
 * {@code workspaces/<workspaceId>/fitness_analyzer.db} 中，因此账号隔离不依赖
 * {@code DEFAULT_PROFILE_ID} 行级标记。</p>
 *
 * <p>每个方法使用独立连接，便于启动阶段在业务 Database 初始化之前使用，也便于测试隔离。</p>
 */
public final class IdentityDatabase {

    /** 身份库结构版本；后续升级走本类内的幂等迁移。 */
    public static final int SCHEMA_VERSION = 1;

    /** 数据库操作（有返回值）。 */
    @FunctionalInterface
    public interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    private static final Object DRIVER_LOCK = new Object();
    private static volatile boolean driverLoaded;

    private final Path file;
    private volatile boolean initialized;

    public IdentityDatabase(Path file) {
        if (file == null) {
            throw new IllegalArgumentException("身份库路径不能为 null");
        }
        this.file = file.toAbsolutePath().normalize();
    }

    public Path file() {
        return file;
    }

    public Path directory() {
        return file.getParent();
    }

    /** 初始化身份库（幂等）：建目录、开 WAL、建表、做一次 integrity_check。 */
    public void initialize() {
        if (initialized) {
            return;
        }
        synchronized (this) {
            if (initialized) {
                return;
            }
            try {
                Files.createDirectories(file.getParent());
                ensureDriver();
                try (Connection connection = open();
                     Statement statement = connection.createStatement()) {
                    statement.execute("PRAGMA journal_mode = WAL");
                }
                try (Connection connection = open()) {
                    createSchema(connection);
                    String integrity = integrityCheck(connection);
                    if (!"ok".equalsIgnoreCase(integrity)) {
                        throw new IdentityStorageException("身份库完整性检查失败：" + integrity);
                    }
                }
                initialized = true;
            } catch (SQLException e) {
                throw new IdentityStorageException("初始化身份库失败：" + file, e);
            } catch (java.io.IOException e) {
                throw new IdentityStorageException("创建身份库目录失败：" + file, e);
            }
        }
    }

    /**
     * 在单个 {@code BEGIN IMMEDIATE} 事务中执行；失败自动回滚。
     *
     * <p>与 {@link #inTransaction(Work, String)} 的区别：先取得 SQLite 写锁再执行事务体，
     * 供“先在事务内重新检查再写入”的归属操作使用（例如工作区唯一 CLOUD owner 绑定）。
     * 并发争用超时抛出 {@link ConcurrentTransactionException}，调用方据此返回稳定的并发错误码，
     * 而不是把半成品写入数据库。</p>
     */
    public <T> T inImmediateTransaction(Work<T> work, String errorMessage) {
        initialize();
        try (Connection connection = open()) {
            connection.setAutoCommit(true);
            try (Statement statement = connection.createStatement()) {
                statement.execute("BEGIN IMMEDIATE");
            } catch (SQLException beginFailure) {
                throw immediateFailure(errorMessage, beginFailure);
            }
            try {
                T result = work.run(connection);
                try (Statement statement = connection.createStatement()) {
                    statement.execute("COMMIT");
                }
                return result;
            } catch (SQLException e) {
                rollbackImmediate(connection);
                throw immediateFailure(errorMessage, e);
            } catch (RuntimeException e) {
                rollbackImmediate(connection);
                throw e;
            }
        } catch (SQLException e) {
            throw new IdentityStorageException(errorMessage, e);
        }
    }

    /** 在单个事务中执行；失败自动回滚。 */
    public <T> T inTransaction(Work<T> work, String errorMessage) {
        initialize();
        try (Connection connection = open()) {
            connection.setAutoCommit(false);
            try {
                T result = work.run(connection);
                connection.commit();
                return result;
            } catch (SQLException e) {
                rollback(connection);
                throw new IdentityStorageException(errorMessage, e);
            } catch (RuntimeException e) {
                rollback(connection);
                throw e;
            }
        } catch (SQLException e) {
            throw new IdentityStorageException(errorMessage, e);
        }
    }

    /** 只读连接；调用方负责关闭。 */
    public Connection getConnection() throws SQLException {
        initialize();
        return open();
    }

    /** 仅测试：切换根目录后允许重新初始化。 */
    public synchronized void resetForTesting() {
        initialized = false;
    }

    private Connection open() throws SQLException {
        Connection connection = DriverManager.getConnection("jdbc:sqlite:"
                + file.toString().replace('\\', '/'));
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA foreign_keys = ON");
            statement.execute("PRAGMA busy_timeout = 5000");
        } catch (SQLException e) {
            try {
                connection.close();
            } catch (SQLException ignored) {
                // 关闭失败不覆盖原始异常
            }
            throw e;
        }
        return connection;
    }

    private static void ensureDriver() {
        if (driverLoaded) {
            return;
        }
        synchronized (DRIVER_LOCK) {
            if (driverLoaded) {
                return;
            }
            try {
                Class.forName("org.sqlite.JDBC");
                driverLoaded = true;
            } catch (ClassNotFoundException e) {
                throw new IdentityStorageException("SQLite JDBC 驱动未找到", e);
            }
        }
    }

    private static void createSchema(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("""
                CREATE TABLE IF NOT EXISTS identity_meta (
                    meta_key TEXT PRIMARY KEY,
                    meta_value TEXT NOT NULL
                )
                """);
            statement.execute("""
                CREATE TABLE IF NOT EXISTS account (
                    id TEXT PRIMARY KEY,
                    kind TEXT NOT NULL,
                    display_name TEXT NOT NULL,
                    email TEXT,
                    status TEXT NOT NULL DEFAULT 'ACTIVE',
                    created_at TEXT NOT NULL,
                    updated_at TEXT,
                    last_login_at TEXT,
                    external_subject TEXT,
                    issuer TEXT
                )
                """);
            // state 默认值：3.4-B A 起新工作区必须先落 PROVISIONING，完成首次初始化/迁移校验后才转 VERIFIED；
            // 只有 3.4-A 旧库里的历史行才会是 ACTIVE（启动 reconcile 会校验后升级为 VERIFIED/FAILED）。
            statement.execute("""
                CREATE TABLE IF NOT EXISTS workspace (
                    id TEXT PRIMARY KEY,
                    display_name TEXT NOT NULL,
                    directory TEXT NOT NULL UNIQUE,
                    state TEXT NOT NULL DEFAULT 'PROVISIONING',
                    created_at TEXT NOT NULL,
                    last_opened_at TEXT,
                    business_schema_version INTEGER,
                    created_by_account_id TEXT,
                    legacy_source TEXT,
                    FOREIGN KEY (created_by_account_id) REFERENCES account(id)
                )
                """);
            statement.execute("""
                CREATE TABLE IF NOT EXISTS account_workspace_binding (
                    account_id TEXT NOT NULL,
                    workspace_id TEXT NOT NULL,
                    role TEXT NOT NULL DEFAULT 'OWNER',
                    bound_at TEXT NOT NULL,
                    PRIMARY KEY (account_id, workspace_id),
                    FOREIGN KEY (account_id) REFERENCES account(id),
                    FOREIGN KEY (workspace_id) REFERENCES workspace(id)
                )
                """);
            statement.execute("""
                CREATE TABLE IF NOT EXISTS device_identity (
                    id TEXT PRIMARY KEY,
                    account_id TEXT,
                    workspace_id TEXT NOT NULL,
                    name TEXT NOT NULL,
                    platform TEXT,
                    created_at TEXT NOT NULL,
                    last_seen_at TEXT,
                    revoked INTEGER NOT NULL DEFAULT 0,
                    FOREIGN KEY (account_id) REFERENCES account(id),
                    FOREIGN KEY (workspace_id) REFERENCES workspace(id)
                )
                """);
            statement.execute("""
                CREATE TABLE IF NOT EXISTS workspace_migration (
                    id TEXT PRIMARY KEY,
                    source_dir TEXT NOT NULL,
                    target_workspace_id TEXT,
                    status TEXT NOT NULL,
                    source_schema INTEGER,
                    target_schema INTEGER,
                    source_db_sha256 TEXT,
                    target_db_sha256 TEXT,
                    started_at TEXT NOT NULL,
                    finished_at TEXT,
                    error TEXT,
                    details_json TEXT,
                    FOREIGN KEY (target_workspace_id) REFERENCES workspace(id)
                )
                """);
            statement.execute("""
                CREATE TABLE IF NOT EXISTS entitlement (
                    id TEXT PRIMARY KEY,
                    account_id TEXT,
                    workspace_id TEXT NOT NULL,
                    feature TEXT NOT NULL,
                    status TEXT NOT NULL,
                    source TEXT NOT NULL,
                    granted_at TEXT NOT NULL,
                    expires_at TEXT,
                    UNIQUE (workspace_id, feature),
                    FOREIGN KEY (workspace_id) REFERENCES workspace(id)
                )
                """);
            statement.execute("""
                CREATE TABLE IF NOT EXISTS identity_event (
                    id TEXT PRIMARY KEY,
                    occurred_at TEXT NOT NULL,
                    event_type TEXT NOT NULL,
                    account_id TEXT,
                    workspace_id TEXT,
                    detail TEXT
                )
                """);
            statement.execute("CREATE INDEX IF NOT EXISTS idx_workspace_state ON workspace(state)");
            statement.execute("""
                CREATE TABLE IF NOT EXISTS cloud_workspace_ownership (
                    workspace_id TEXT PRIMARY KEY REFERENCES workspace(id),
                    owner_account_id TEXT NOT NULL,
                    remote_workspace_id TEXT,
                    state TEXT NOT NULL DEFAULT 'REGISTERED'
                )
                """);
            // Retain historical cloud ownership even when a local binding was removed.
            statement.execute("""
                INSERT OR IGNORE INTO cloud_workspace_ownership(workspace_id,owner_account_id,state)
                SELECT e.workspace_id,COALESCE(e.account_id,'UNKNOWN'),'REGISTERED'
                FROM identity_event e JOIN workspace w ON w.id=e.workspace_id
                WHERE e.event_type='CLOUD_WORKSPACE_BIND' ORDER BY e.occurred_at
                """);
            statement.execute("CREATE INDEX IF NOT EXISTS idx_device_workspace ON device_identity(workspace_id)");
            statement.execute("CREATE INDEX IF NOT EXISTS idx_migration_source ON workspace_migration(source_dir)");
        }
        try (PreparedStatement meta = connection.prepareStatement(
                "INSERT OR IGNORE INTO identity_meta(meta_key, meta_value) VALUES (?, ?)")) {
            meta.setString(1, "schema_version");
            meta.setString(2, String.valueOf(SCHEMA_VERSION));
            meta.executeUpdate();
        }
    }

    private static String integrityCheck(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA integrity_check")) {
            return rs.next() ? rs.getString(1) : "unknown";
        }
    }

    private static void rollback(Connection connection) {
        try {
            connection.rollback();
        } catch (SQLException ignored) {
            // 回滚失败不覆盖原始异常
        }
    }

    private static void rollbackImmediate(Connection connection) {
        try (Statement statement = connection.createStatement()) {
            statement.execute("ROLLBACK");
        } catch (SQLException ignored) {
            // 回滚失败不覆盖原始异常
        }
    }

    private static IdentityStorageException immediateFailure(String errorMessage, SQLException failure) {
        if (isBusy(failure)) {
            return new ConcurrentTransactionException(errorMessage, failure);
        }
        return new IdentityStorageException(errorMessage, failure);
    }

    /** 识别 SQLite BUSY/LOCKED（并发写事务争用）；不依赖单一驱动错误码。 */
    private static boolean isBusy(SQLException failure) {
        for (SQLException current = failure; current != null; current = current.getNextException()) {
            String message = current.getMessage() == null
                    ? "" : current.getMessage().toLowerCase(java.util.Locale.ROOT);
            if (current.getErrorCode() == 5 || current.getErrorCode() == 6
                    || message.contains("busy") || message.contains("locked")) {
                return true;
            }
        }
        return false;
    }

    /** 并发写事务争用：事务未写入任何状态，调用方应返回稳定的并发冲突码并提示重试。 */
    public static final class ConcurrentTransactionException extends IdentityStorageException {
        public ConcurrentTransactionException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
