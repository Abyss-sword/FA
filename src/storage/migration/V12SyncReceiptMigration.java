package storage.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** v12 同步收据：持久化已成功请求的幂等凭据，重放优先于处方冲突检查。 */
public final class V12SyncReceiptMigration implements Migration, MigrationDetails {

    public static final int VERSION = 12;
    public static final String NAME = "v12-sync-receipt";
    public static final String TABLE = "sync_receipt";

    private static final String CREATE_TABLE_SQL = """
            CREATE TABLE IF NOT EXISTS sync_receipt (
                client_id TEXT NOT NULL,
                revision INTEGER NOT NULL,
                payload_hash TEXT NOT NULL,
                session_id INTEGER,
                plan_name TEXT,
                received_at TEXT NOT NULL,
                PRIMARY KEY (client_id, revision)
            )
            """;

    public static final String INDEX_HASH = "idx_sync_receipt_hash";
    public static final String INDEX_SESSION = "idx_sync_receipt_session";

    private static final List<String> INDEX_SQL = List.of(
            "CREATE INDEX IF NOT EXISTS " + INDEX_HASH + " ON sync_receipt(payload_hash)",
            "CREATE INDEX IF NOT EXISTS " + INDEX_SESSION + " ON sync_receipt(session_id)");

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
        counts.put("syncReceiptRows", MigrationVerifier.count(connection,
                "SELECT COUNT(*) FROM " + TABLE));
        return counts;
    }
}
