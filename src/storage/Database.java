package storage;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import storage.migration.MigrationResult;
import storage.migration.MigrationRunner;
import util.AppLog;
import util.StoragePaths;

/**
 * SQLite 连接与表结构统一入口。
 *
 * <p>此前三个存储类各自维护一份连接逻辑与建表 SQL，导致：
 * <ul>
 *   <li>每个连接都重新加载驱动、没有统一的 PRAGMA 设置；</li>
 *   <li>{@code foreign_keys} 从未开启（声明的 ON DELETE CASCADE 实际不生效）；</li>
 *   <li>表结构分散、没有索引，也没有任何完整性检查。</li>
 * </ul>
 *
 * <p>现在所有数据库访问都经过本类：
 * <ul>
 *   <li>连接统一设置 {@code foreign_keys=ON}、{@code busy_timeout=5000}；</li>
 *   <li>数据库开启 WAL；</li>
 *   <li>结构版本 v11：v1–v7 内联迁移，v8 起由 {@code storage.migration.MigrationRunner}
 *       备份、临时库演练、事务执行并写 migration_log（v9 = EX-01 动作库，
 *       v10 = PH-01 加密照片索引，v11 = M4 MEM-01 Agent 长期记忆，v12 = M6 同步收据，v13 = 3.3-B 自适应闭环/record UUID，v14 = 数据集完整 rehydrate，v21 = 3.5-B Lite 同步冲突日志）；</li>
 *   <li>表结构与索引集中创建，启动时做一次 {@code integrity_check}；</li>
 *   <li>写操作通过 {@link #inTransaction} 保证原子性，失败抛 {@link StorageException}。</li>
 * </ul>
 */
public final class Database {

    /** 当前数据库结构版本；v1–v7 由本类内联迁移处理，v8 起交给 MigrationRunner 版本化执行。 */
    public static final int SCHEMA_VERSION = 21;

    /** v1–v7 内联迁移的终点版本；再往后的版本由 storage.migration.MigrationRunner 执行。 */
    static final int LEGACY_SCHEMA_VERSION = 7;

    /** 默认档案的固定 UUID（单用户首期）；v8 迁移据此回填旧数据，存储层据此写新数据。 */
    public static final String DEFAULT_PROFILE_ID = "00000000-0000-0000-0000-000000000001";

    /** 数据库操作（有返回值）。 */
    @FunctionalInterface
    public interface ResultWork<T> {
        T run(Connection connection) throws SQLException;
    }

    private static final Object LOCK = new Object();
    private static volatile boolean initialized;

    private Database() {
    }

    /**
     * 初始化数据库：加载驱动、建表、建索引、开启 WAL，并做完整性检查。
     * 重复调用只执行一次；失败抛 {@link StorageException}。
     */
    public static void initialize() {
        if (initialized) {
            return;
        }
        synchronized (LOCK) {
            if (initialized) {
                return;
            }
            try {
                Class.forName("org.sqlite.JDBC");
            } catch (ClassNotFoundException e) {
                throw new StorageException("SQLite JDBC 驱动未找到，请确认依赖已打包", e);
            }
            try (Connection connection = newConnection()) {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("PRAGMA journal_mode = WAL");
                }
                createSchema(connection);
                // v1–v7 沿用内联迁移；v8 起改走 MigrationRunner（迁移前快照 + 临时库演练 + 事务 + 日志 + 校验）。
                applyLegacyMigrations(connection);
                MigrationResult migration = MigrationRunner.run(connection);
                // 最后建索引：v7 的 client_id 部分唯一索引依赖迁移新增的列；v8 索引由迁移自己创建。
                createIndexes(connection);
                String integrity = integrityCheck(connection);
                if (!"ok".equalsIgnoreCase(integrity)) {
                    AppLog.error("数据库完整性检查未通过：" + integrity);
                }
                initialized = true;
                if (migration.migrated()) {
                    AppLog.info("数据库结构迁移完成：" + migration.summary());
                }
                AppLog.info("数据库初始化完成：" + StoragePaths.dbPath());
            } catch (SQLException e) {
                throw new StorageException("初始化数据库失败：" + StoragePaths.dbPath(), e);
            }
        }
    }

    /**
     * 获取连接（自动完成初始化）。调用方负责关闭。
     */
    public static Connection getConnection() throws SQLException {
        initialize();
        return newConnection();
    }

    private static Connection newConnection() throws SQLException {
        Connection connection = DriverManager.getConnection(StoragePaths.dbUrl());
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

    /** 在单个事务中执行操作，失败自动回滚并抛出 {@link StorageException}。 */
    public static <T> T inTransaction(ResultWork<T> work, String errorMessage) {
        initialize();
        try (Connection connection = newConnection()) {
            connection.setAutoCommit(false);
            try {
                T result = work.run(connection);
                connection.commit();
                return result;
            } catch (SQLException e) {
                rollback(connection);
                throw new StorageException(errorMessage, e);
            } catch (RuntimeException e) {
                rollback(connection);
                throw e;
            }
        } catch (SQLException e) {
            throw new StorageException(errorMessage, e);
        }
    }

    private static void rollback(Connection connection) {
        try {
            connection.rollback();
        } catch (SQLException e) {
            AppLog.error("事务回滚失败", e);
        }
    }

    /** 执行 SQLite 完整性检查，返回 "ok" 或问题描述。 */
    public static String integrityCheck() {
        try (Connection connection = getConnection()) {
            return integrityCheck(connection);
        } catch (SQLException e) {
            throw new StorageException("数据库完整性检查失败", e);
        }
    }

    /** 仅测试：允许切换数据目录后重新初始化。 */
    public static synchronized void resetForTesting() {
        initialized = false;
    }

    /**
     * 安全重启/切换工作区：checkpoint 当前库并清空初始化标记。
     *
     * <p>本类每个操作都用短连接（{@link #getConnection()}），没有常驻连接；
     * 因此这里只需要把 WAL 收回主库并允许下一次访问按新的 {@link StoragePaths#dataDir()} 重新初始化。
     * 调用方必须保证已停止后台任务与 LAN API，再切换目录。</p>
     */
    public static synchronized void closeForWorkspaceSwitch() {
        if (!initialized) {
            return;
        }
        try (Connection connection = DriverManager.getConnection(StoragePaths.dbUrl());
             Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA wal_checkpoint(TRUNCATE)");
        } catch (Exception ignored) {
            // 数据库不可用时仍允许切换；下次启动会重新做完整性检查
        }
        initialized = false;
    }

    /** 读取当前数据库结构版本（PRAGMA user_version）。 */
    public static int getSchemaVersion() {
        try (Connection connection = getConnection()) {
            return readUserVersion(connection);
        } catch (SQLException e) {
            throw new StorageException("读取数据库结构版本失败", e);
        }
    }

    /** v1–v7 的内联迁移（历史路径）；完成后 user_version 停在 {@link #LEGACY_SCHEMA_VERSION}。 */
    private static void applyLegacyMigrations(Connection connection) throws SQLException {
        int current = readUserVersion(connection);
        if (current >= LEGACY_SCHEMA_VERSION) {
            return;
        }
        // v1：基线版本，表结构由 createSchema 创建。
        // v2：饮食记录增加餐次字段。
        try (Statement statement = connection.createStatement()) {
            if (current < 2 && !hasColumn(connection, "diet_entry", "meal")) {
                statement.execute("ALTER TABLE diet_entry ADD COLUMN meal TEXT NOT NULL DEFAULT ''");
            }
            if (current < 3 && !hasColumn(connection, "training_session", "title")) {
                statement.execute("ALTER TABLE training_session ADD COLUMN title TEXT NOT NULL DEFAULT ''");
            }
            if (!hasColumn(connection, "planned_workout", "name")) {
                statement.execute("ALTER TABLE planned_workout ADD COLUMN name TEXT NOT NULL DEFAULT ''");
            }
            if (current < 5 && !hasColumn(connection, "training_record", "rest_seconds")) {
                statement.execute("ALTER TABLE training_record ADD COLUMN rest_seconds INTEGER NOT NULL DEFAULT 0");
            }
            if (current < 5 && !hasColumn(connection, "training_set", "warmup")) {
                statement.execute("ALTER TABLE training_set ADD COLUMN warmup INTEGER NOT NULL DEFAULT 0");
                statement.execute("ALTER TABLE training_set ADD COLUMN rpe REAL");
                statement.execute("ALTER TABLE training_set ADD COLUMN rir REAL");
                statement.execute("ALTER TABLE training_set ADD COLUMN rest_seconds INTEGER NOT NULL DEFAULT 0");
                statement.execute("ALTER TABLE training_set ADD COLUMN failed INTEGER NOT NULL DEFAULT 0");
            }
            if (current < 6) {
                // v6：旧版本把组间休息秒数写进了 velocity（动作速度）字段，这里搬到 rest_seconds。
                // 30/60/90/120/180 秒是旧界面仅有的几个选项，正常动作速度不会落在这些值上。
                statement.execute("""
                        UPDATE training_record
                           SET rest_seconds = CAST(ROUND(velocity) AS INTEGER),
                               velocity = 0
                         WHERE rest_seconds <= 0
                           AND velocity IN (30, 60, 90, 120, 180)
                        """);
            }
            if (current < 7) {
                // v7（M1-03）：组/会话的稳定 client_id、状态与 revision、会话时间线/时区，
                // 草稿表由 createSchema 建；diet_entry 的份量/完整度/来源列为 M1-10 预留。
                // 每列都用 hasColumn 守卫，重复执行或新旧库交叉升级都幂等。
                // 旧数据的 NULL 保持 NULL（绝不伪造 0/空串），状态列由 SQLite 默认值补齐为 COMPLETED。
                addColumnIfMissing(connection, "training_set", "client_id", "TEXT");
                addColumnIfMissing(connection, "training_set", "state", "TEXT NOT NULL DEFAULT 'COMPLETED'");
                addColumnIfMissing(connection, "training_set", "revision", "INTEGER NOT NULL DEFAULT 1");
                addColumnIfMissing(connection, "training_set", "completed_at", "TIMESTAMP");
                addColumnIfMissing(connection, "training_session", "client_id", "TEXT");
                addColumnIfMissing(connection, "training_session", "status", "TEXT NOT NULL DEFAULT 'COMPLETED'");
                addColumnIfMissing(connection, "training_session", "local_started_at", "TIMESTAMP");
                addColumnIfMissing(connection, "training_session", "ended_at", "TIMESTAMP");
                addColumnIfMissing(connection, "training_session", "zone_id", "TEXT");
                addColumnIfMissing(connection, "training_session", "revision", "INTEGER NOT NULL DEFAULT 1");
                addColumnIfMissing(connection, "diet_entry", "basis", "TEXT");
                addColumnIfMissing(connection, "diet_entry", "portion_grams", "REAL");
                addColumnIfMissing(connection, "diet_entry", "completeness", "TEXT");
                addColumnIfMissing(connection, "diet_entry", "provenance", "TEXT");
            }
            statement.execute("PRAGMA user_version = " + LEGACY_SCHEMA_VERSION);
        }
        if (current == 0) {
            AppLog.info("数据库基线结构已创建：v" + LEGACY_SCHEMA_VERSION + "（v8+ 交给 MigrationRunner）");
        } else {
            AppLog.info("旧版内核迁移完成：" + current + " -> v" + LEGACY_SCHEMA_VERSION);
        }
    }

    private static boolean hasColumn(Connection connection, String table, String column) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                if (column.equalsIgnoreCase(rs.getString("name"))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 幂等加列：列已存在时直接跳过（迁移与 createSchema 交叉执行的安全网）。 */
    private static void addColumnIfMissing(Connection connection, String table, String column,
                                           String definition) throws SQLException {
        if (hasColumn(connection, table, column)) {
            return;
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
        }
    }

    private static int readUserVersion(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA user_version")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private static String integrityCheck(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA integrity_check")) {
            return rs.next() ? rs.getString(1) : "unknown";
        }
    }

    private static void createSchema(Connection connection) throws SQLException {
        List<String> statements = List.of(
                """
                CREATE TABLE IF NOT EXISTS training_plan (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    name TEXT NOT NULL,
                    description TEXT,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS training_session (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    user_id INTEGER NOT NULL,
                    plan_id INTEGER NOT NULL,
                    training_date DATE NOT NULL,
                    title TEXT NOT NULL DEFAULT '',
                    duration INTEGER,
                    total_volume REAL,
                    client_id TEXT,
                    status TEXT NOT NULL DEFAULT 'COMPLETED',
                    local_started_at TIMESTAMP,
                    ended_at TIMESTAMP,
                    zone_id TEXT,
                    revision INTEGER NOT NULL DEFAULT 1
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS training_record (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    session_id INTEGER NOT NULL,
                    exercise_name TEXT NOT NULL,
                    rpe REAL DEFAULT 0,
                    velocity REAL DEFAULT 0,
                    rest_seconds INTEGER NOT NULL DEFAULT 0,
                    uuid TEXT,
                    FOREIGN KEY (session_id) REFERENCES training_session(id) ON DELETE CASCADE
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS training_set (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    record_id INTEGER NOT NULL,
                    set_order INTEGER NOT NULL,
                    weight REAL NOT NULL,
                    reps INTEGER NOT NULL,
                    warmup INTEGER NOT NULL DEFAULT 0,
                    rpe REAL,
                    rir REAL,
                    rest_seconds INTEGER NOT NULL DEFAULT 0,
                    failed INTEGER NOT NULL DEFAULT 0,
                    client_id TEXT,
                    state TEXT NOT NULL DEFAULT 'COMPLETED',
                    revision INTEGER NOT NULL DEFAULT 1,
                    completed_at TIMESTAMP,
                    FOREIGN KEY (record_id) REFERENCES training_record(id) ON DELETE CASCADE
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS body_data (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    user_id INTEGER NOT NULL,
                    date DATE NOT NULL,
                    height REAL,
                    weight REAL,
                    body_fat REAL,
                    bicep REAL,
                    forearm REAL,
                    chest REAL,
                    waist REAL,
                    hip REAL,
                    thigh REAL,
                    calf REAL,
                    neck REAL
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS diet_entry (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    entry_date DATE NOT NULL,
                    meal TEXT NOT NULL DEFAULT '',
                    name TEXT NOT NULL,
                    calories REAL NOT NULL DEFAULT 0,
                    protein REAL NOT NULL DEFAULT 0,
                    carbs REAL NOT NULL DEFAULT 0,
                    fat REAL NOT NULL DEFAULT 0,
                    basis TEXT,
                    portion_grams REAL,
                    completeness TEXT,
                    provenance TEXT
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS diet_favorite (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    name TEXT NOT NULL UNIQUE,
                    calories REAL NOT NULL DEFAULT 0,
                    protein REAL NOT NULL DEFAULT 0,
                    carbs REAL NOT NULL DEFAULT 0,
                    fat REAL NOT NULL DEFAULT 0
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS deleted_item (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    item_type TEXT NOT NULL,
                    label TEXT NOT NULL,
                    payload TEXT NOT NULL,
                    deleted_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS planned_workout (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    plan_name TEXT NOT NULL,
                    workout_date DATE NOT NULL,
                    name TEXT NOT NULL DEFAULT '',
                    focus TEXT,
                    UNIQUE(plan_name, workout_date)
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS planned_workout_exercise (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    workout_id INTEGER NOT NULL,
                    sort_order INTEGER NOT NULL,
                    name TEXT NOT NULL,
                    sets INTEGER NOT NULL,
                    reps INTEGER NOT NULL,
                    rpe REAL,
                    weight REAL,
                    FOREIGN KEY (workout_id) REFERENCES planned_workout(id) ON DELETE CASCADE
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS template (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    name TEXT NOT NULL UNIQUE,
                    description TEXT,
                    template_type TEXT NOT NULL,
                    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS template_exercise (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    template_id INTEGER NOT NULL,
                    sort_order INTEGER NOT NULL,
                    name TEXT NOT NULL,
                    muscle_group TEXT NOT NULL,
                    exercise_type TEXT NOT NULL,
                    FOREIGN KEY (template_id) REFERENCES template(id) ON DELETE CASCADE
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS weekly_plan (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    plan_name TEXT NOT NULL UNIQUE,
                    content TEXT,
                    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS ai_conversation (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    plan_name TEXT NOT NULL,
                    conversation_id TEXT NOT NULL,
                    title TEXT,
                    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                    UNIQUE(plan_name, conversation_id)
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS ai_message (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    conversation_pk INTEGER NOT NULL,
                    sort_order INTEGER NOT NULL,
                    role TEXT NOT NULL,
                    content TEXT,
                    FOREIGN KEY (conversation_pk) REFERENCES ai_conversation(id) ON DELETE CASCADE
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS plan_exercise (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    plan_id INTEGER NOT NULL,
                    sort_order INTEGER NOT NULL,
                    name TEXT NOT NULL,
                    muscle_group TEXT NOT NULL,
                    exercise_type TEXT NOT NULL,
                    FOREIGN KEY (plan_id) REFERENCES training_plan(id) ON DELETE CASCADE
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS plan_set (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    plan_id INTEGER NOT NULL,
                    exercise_name TEXT NOT NULL,
                    set_order INTEGER NOT NULL,
                    weight REAL NOT NULL,
                    reps INTEGER NOT NULL,
                    warmup INTEGER NOT NULL DEFAULT 0,
                    rpe REAL,
                    rir REAL,
                    rest_seconds INTEGER NOT NULL DEFAULT 0,
                    failed INTEGER NOT NULL DEFAULT 0,
                    FOREIGN KEY (plan_id) REFERENCES training_plan(id) ON DELETE CASCADE
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS diet_plan (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    plan_date DATE NOT NULL,
                    meal TEXT NOT NULL,
                    food TEXT NOT NULL,
                    calories REAL NOT NULL DEFAULT 0,
                    protein REAL NOT NULL DEFAULT 0,
                    carbs REAL NOT NULL DEFAULT 0,
                    fat REAL NOT NULL DEFAULT 0,
                    done INTEGER NOT NULL DEFAULT 0
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS workout_session_draft (
                    session_key TEXT PRIMARY KEY,
                    plan_name TEXT NOT NULL DEFAULT '',
                    payload_json TEXT NOT NULL,
                    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                    revision INTEGER NOT NULL DEFAULT 1
                )
                """
        );
        try (Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }

    private static void createIndexes(Connection connection) {
        List<String> statements = List.of(
                "CREATE INDEX IF NOT EXISTS idx_session_plan_date ON training_session(plan_id, training_date)",
                "CREATE INDEX IF NOT EXISTS idx_record_session ON training_record(session_id)",
                "CREATE INDEX IF NOT EXISTS idx_set_record ON training_set(record_id, set_order)",
                // v7：client_id 只对非 NULL 行做部分唯一索引，历史数据（NULL）不受影响。
                "CREATE UNIQUE INDEX IF NOT EXISTS ux_training_session_client_id ON training_session(client_id) WHERE client_id IS NOT NULL",
                "CREATE UNIQUE INDEX IF NOT EXISTS ux_training_set_client_id ON training_set(client_id) WHERE client_id IS NOT NULL",
                "CREATE INDEX IF NOT EXISTS idx_body_user_date ON body_data(user_id, date)",
                "CREATE UNIQUE INDEX IF NOT EXISTS ux_plan_name ON training_plan(name)",
                "CREATE UNIQUE INDEX IF NOT EXISTS ux_body_user_date ON body_data(user_id, date)",
                "CREATE INDEX IF NOT EXISTS idx_diet_entry_date ON diet_entry(entry_date)",
                "CREATE INDEX IF NOT EXISTS idx_planned_plan_date ON planned_workout(plan_name, workout_date)",
                "CREATE INDEX IF NOT EXISTS idx_planned_ex_workout ON planned_workout_exercise(workout_id, sort_order)",
                "CREATE INDEX IF NOT EXISTS idx_diet_plan_date ON diet_plan(plan_date)",
                "CREATE INDEX IF NOT EXISTS idx_plan_exercise_plan ON plan_exercise(plan_id, sort_order)",
                "CREATE INDEX IF NOT EXISTS idx_ai_message_conv ON ai_message(conversation_pk, sort_order)",
                "CREATE INDEX IF NOT EXISTS idx_template_exercise ON template_exercise(template_id, sort_order)"
        );
        for (String sql : statements) {
            try (Statement statement = connection.createStatement()) {
                statement.execute(sql);
            } catch (SQLException e) {
                // 历史数据可能有重复，唯一索引建不上时保留普通查询能力并记录告警
                AppLog.warn("创建索引失败（历史数据可能重复）：" + sql + " -> " + e.getMessage());
            }
        }
        // v8/v10/v11 索引的 DDL 由对应迁移维护；已迁移的库这里幂等补齐，避免两处清单漂移。
        try {
            storage.migration.V8DomainMigration.createIndexes(connection);
        } catch (SQLException e) {
            AppLog.warn("创建 v8 索引失败：" + e.getMessage());
        }
        try {
            storage.migration.V10PhotoMigration.createIndexes(connection);
        } catch (SQLException e) {
            AppLog.warn("创建 v10 照片索引失败：" + e.getMessage());
        }
        try {
            storage.migration.V11AgentMemoryMigration.createIndexes(connection);
        } catch (SQLException e) {
            AppLog.warn("创建 v11 Agent 记忆索引失败：" + e.getMessage());
        }
        try {
            storage.migration.V12SyncReceiptMigration.createIndexes(connection);
        } catch (SQLException e) {
            AppLog.warn("创建 v12 同步收据索引失败：" + e.getMessage());
        }
    }
}