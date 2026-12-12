package sync;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import storage.Database;
import storage.migration.Migration;
import storage.migration.Migrations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 契约 §6：V21 sync_conflict 表必须在真实迁移后存在，且桌面落地库版本为 21。 */
class V21SyncConflictMigrationTest {

    @Test
    void schemaVersionIsTwentyOne() {
        SyncTestHarness.ensure();
        assertEquals(21, Database.SCHEMA_VERSION);
        assertEquals(21, Database.getSchemaVersion());
    }

    @Test
    void v21MigrationIsRegisteredAndLast() {
        List<Migration> migrations = Migrations.all();
        assertTrue(migrations.size() >= 14);
        Migration last = migrations.get(migrations.size() - 1);
        assertEquals(21, last.version());
        String migrationName = last.name().toLowerCase(java.util.Locale.ROOT);
        assertTrue(migrationName.contains("sync"), "最后的迁移应为 V21 同步冲突表，实际="
                + last.name());
    }

    @Test
    void syncConflictTableAndIndexesExist() throws Exception {
        SyncTestHarness.ensure();
        List<String> columns = new ArrayList<>();
        try (Connection connection = Database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "PRAGMA table_info(sync_conflict)");
             ResultSet rs = statement.executeQuery()) {
            while (rs.next()) {
                columns.add(rs.getString("name"));
            }
        }
        assertTrue(columns.containsAll(List.of("id", "workspace_id", "entity_type",
                "entity_id", "local_uuid", "remote_server_seq", "remote_sha256",
                "existing_sha256", "reason", "created_at")), "实际列=" + columns);
        List<String> indexes = new ArrayList<>();
        try (Connection connection = Database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT name FROM sqlite_master WHERE type='index' AND tbl_name='sync_conflict'");
             ResultSet rs = statement.executeQuery()) {
            while (rs.next()) {
                indexes.add(rs.getString(1));
            }
        }
        assertTrue(indexes.contains("ux_sync_conflict_identity"), "实际索引=" + indexes);
        assertTrue(indexes.contains("idx_sync_conflict_workspace_time"),
                "实际索引=" + indexes);
        assertNotNull(SyncTestHarness.queryString(
                "SELECT name FROM sqlite_master WHERE type='table' AND name='sync_conflict'"));
    }
}
