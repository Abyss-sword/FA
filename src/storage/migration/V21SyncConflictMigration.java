package storage.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * v21：3.5-B Lite 同步冲突日志。
 *
 * <p>同实体同 revision 不同内容时服务端保留双方；桌面导入时原记录不动，新记录以
 * 确定性派生 UUID 保存，并在本表写一条可审计指针（工作区/实体/双方哈希/远端 seq）。
 * 不保存明文、密钥或恢复凭据。</p>
 */
public final class V21SyncConflictMigration implements Migration, MigrationDetails {

    public static final int VERSION = 21;
    public static final String NAME = "v21-sync-conflict";
    public static final String TABLE = "sync_conflict";
    public static final String INDEX_IDENTITY = "ux_sync_conflict_identity";
    public static final String INDEX_WORKSPACE_TIME = "idx_sync_conflict_workspace_time";

    public static final List<String> COLUMNS = List.of("id", "workspace_id", "entity_type",
            "entity_id", "local_uuid", "remote_server_seq", "remote_sha256", "existing_sha256",
            "reason", "created_at");

    private static final String CREATE_TABLE_SQL = """
            CREATE TABLE IF NOT EXISTS sync_conflict (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                workspace_id TEXT NOT NULL,
                entity_type TEXT NOT NULL,
                entity_id TEXT NOT NULL,
                local_uuid TEXT NOT NULL,
                remote_server_seq INTEGER,
                remote_sha256 TEXT,
                existing_sha256 TEXT,
                reason TEXT NOT NULL,
                created_at TEXT NOT NULL
            )
            """;

    private static final List<String> INDEX_SQL = List.of(
            "CREATE UNIQUE INDEX IF NOT EXISTS " + INDEX_IDENTITY
                    + " ON sync_conflict(workspace_id, entity_type, entity_id, local_uuid)",
            "CREATE INDEX IF NOT EXISTS " + INDEX_WORKSPACE_TIME
                    + " ON sync_conflict(workspace_id, created_at)");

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
            for (String sql : INDEX_SQL) {
                statement.execute(sql);
            }
        }
    }

    @Override
    public Map<String, Long> reportCounts(Connection connection) throws SQLException {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("syncConflictRows", MigrationVerifier.count(connection,
                "SELECT COUNT(*) FROM " + TABLE));
        return counts;
    }
}
