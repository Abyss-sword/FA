package storage.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * v11 Agent 长期记忆迁移（M4 MEM-01）：建立 {@code agent_memory} 表与唯一身份索引。
 *
 * <p>表结构：</p>
 * <ul>
 *   <li>{@code id}：全局唯一记忆 id（TEXT 主键，UUID）；</li>
 *   <li>{@code profile_id + category + memory_key}：记忆身份，唯一索引保证同档案同类别同键只有一行；</li>
 *   <li>{@code value/source/confidence}：记忆内容、来源与置信档（不伪造事实）；</li>
 *   <li>{@code created_at/updated_at/deleted_at}：ISO-8601 文本时间；软删除保留行；</li>
 *   <li>{@code revision}：从 1 开始，更新走 CAS。</li>
 * </ul>
 *
 * <p>幂等：表/索引均用 {@code IF NOT EXISTS}，迁移重复执行不会丢数据；
 * 迁移只建结构，不伪造任何记忆行。</p>
 */
public final class V11AgentMemoryMigration implements Migration, MigrationDetails {

    /** 迁移版本号。 */
    public static final int VERSION = 11;

    /** 迁移名称（写入 migration_log）。 */
    public static final String NAME = "v11-agent-memory";

    /** 记忆表名。 */
    public static final String TABLE = "agent_memory";

    /** 唯一身份索引：profile_id + category + memory_key。 */
    public static final String INDEX_UNIQUE = "ux_agent_memory_profile_category_key";

    /** 档案列表索引（按更新时间倒序读取）。 */
    public static final String INDEX_PROFILE = "idx_agent_memory_profile_updated";

    /** 建表 SQL。 */
    private static final String CREATE_TABLE_SQL = """
            CREATE TABLE IF NOT EXISTS agent_memory (
                id TEXT PRIMARY KEY,
                profile_id TEXT NOT NULL,
                category TEXT NOT NULL,
                memory_key TEXT NOT NULL,
                value TEXT NOT NULL,
                source TEXT,
                confidence TEXT NOT NULL,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL,
                deleted_at TEXT,
                revision INTEGER NOT NULL DEFAULT 1
            )
            """;

    /** 索引 SQL；启动时由 {@link #createIndexes(Connection)} 幂等补齐。 */
    private static final List<String> INDEX_SQL = List.of(
            "CREATE UNIQUE INDEX IF NOT EXISTS " + INDEX_UNIQUE
                    + " ON agent_memory(profile_id, category, memory_key)",
            "CREATE INDEX IF NOT EXISTS " + INDEX_PROFILE
                    + " ON agent_memory(profile_id, updated_at)");

    @Override
    public int version() {
        return VERSION;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public void apply(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(CREATE_TABLE_SQL);
        }
        createIndexes(connection);
    }

    /**
     * 幂等创建 v11 索引；{@code storage.Database#createIndexes} 在每次启动时也会调用补齐，
     * 避免“迁移早就跑过、索引被手工删掉”的库长期缺索引。表不存在时直接返回。
     */
    public static void createIndexes(Connection connection) throws SQLException {
        if (!MigrationVerifier.tableExists(connection, TABLE)) {
            return;
        }
        try (Statement statement = connection.createStatement()) {
            for (String sql : INDEX_SQL) {
                statement.execute(sql);
            }
        }
    }

    @Override
    public Map<String, Long> reportCounts(Connection connection) throws SQLException {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("agentMemoryRows", MigrationVerifier.count(connection,
                "SELECT COUNT(*) FROM " + TABLE));
        return counts;
    }
}
