package storage.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;

/** v14：数据集快照增加完整可 rehydrate 的序列化载荷。 */
public final class V14DatasetRehydrateMigration implements Migration, MigrationDetails {

    public static final int VERSION = 14;
    public static final String NAME = "v14-dataset-rehydrate";
    public static final String TABLE = V13AdaptiveMigration.SNAPSHOT_TABLE;
    public static final String COLUMN = "dataset_blob";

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
        if (!MigrationVerifier.columnExists(connection, TABLE, COLUMN)) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("ALTER TABLE " + TABLE + " ADD COLUMN " + COLUMN + " TEXT");
            }
        }
    }

    @Override
    public Map<String, Long> reportCounts(Connection connection) throws SQLException {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("datasetSnapshots", MigrationVerifier.count(connection,
                "SELECT COUNT(*) FROM " + TABLE));
        return counts;
    }
}
