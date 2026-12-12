package backup;

import static backup.BackupSecurityFixture.AGENT_AUDIT_MARKER;
import static backup.BackupSecurityFixture.CACHE_MARKER;
import static backup.BackupSecurityFixture.CHAT_MARKER;
import static backup.BackupSecurityFixture.DELETED_MEMORY_MARKER;
import static backup.BackupSecurityFixture.DELETED_PHOTO_NOTE_MARKER;
import static backup.BackupSecurityFixture.DRAFT_MARKER;
import static backup.BackupSecurityFixture.MEMORY_MARKER;
import static backup.BackupSecurityFixture.PHOTO_NOTE_MARKER;
import static backup.BackupSecurityFixture.PROFILE_MARKER;
import static backup.BackupSecurityFixture.RECYCLE_MARKER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.backup.BackupScope;
import application.backup.BackupSnapshotService;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A2 逐表明细矩阵：Schema v21 的 43 张业务表一张不漏地核对备份策略。
 *
 * <p>BASE：照片/AI 聊天/Agent 记忆/缓存四类可选表清零，其余表行数保持不变；
 * 全量：仅缓存表清零、软删除行剔除，其余表逐表一致。测试使用真实临时 SQLite
 * （{@code Database.initialize()} 建到 v20）与真实快照/VACUUM 过滤，无替身。</p>
 */
class BackupTableMatrixTest {

    /** Schema v21 业务表总数（v20 的 42 张 + v21 sync_conflict）。 */
    private static final int SCHEMA_V21_TABLES = 43;

    /** 基础范围内永远排除的派生缓存。 */
    private static final Set<String> ALWAYS_EXCLUDED = Set.of("analysis_dataset_snapshot");

    /** 需要显式授权、BASE 下整表排除的可选敏感表。 */
    private static final Set<String> OPTIONAL_EXCLUDED = Set.of(
            "ai_conversation", "ai_message", "agent_memory", "progress_photo");

    /** 开启对应范围后仍必须剔除软删除行的表。 */
    private static final Set<String> SOFT_DELETE_TABLES = Set.of(
            "agent_memory", "progress_photo");

    @TempDir
    Path temp;

    private BackupSecurityFixture fixture;

    @BeforeEach
    void setUp() throws Exception {
        fixture = BackupSecurityFixture.create(temp);
        fixture.seedAll();
        fixture.seedFullMatrix();
    }

    @AfterEach
    void tearDown() {
        fixture.close();
    }

    @Test
    void baseScopeCoversEveryTableWithoutDuplicatingOptionalSensitiveRows() throws Exception {
        Path live = fixture.workspaceDir.resolve("fitness_analyzer.db");
        Map<String, Long> liveCounts = tableCounts(live);
        assertEquals(SCHEMA_V21_TABLES, liveCounts.size(),
                "Schema v21 应有 43 张业务表（实际：" + liveCounts.keySet() + "）");
        for (Map.Entry<String, Long> entry : liveCounts.entrySet()) {
            assertTrue(entry.getValue() > 0,
                    "逐表矩阵要求每张表都有代表性数据：" + entry.getKey());
        }

        BackupSnapshotService.BackupSnapshot snapshot = fixture.snapshot(BackupScope.BASE);
        try {
            Path db = snapshot.databaseFile();
            Map<String, Long> snapCounts = tableCounts(db);
            assertEquals(liveCounts.keySet(), snapCounts.keySet(),
                    "过滤只能清空行，不能删除表结构");
            for (String table : liveCounts.keySet()) {
                long expected = ALWAYS_EXCLUDED.contains(table)
                        || OPTIONAL_EXCLUDED.contains(table) ? 0L : liveCounts.get(table);
                assertEquals(expected, snapCounts.get(table),
                        "BASE 范围表策略不符：" + table);
            }
            // 可选敏感表整表清零；其内容标记不得出现在快照数据库里。
            BackupSecurityFixture.assertTreeFreeOf(db, CHAT_MARKER, MEMORY_MARKER,
                    PHOTO_NOTE_MARKER, DELETED_MEMORY_MARKER, DELETED_PHOTO_NOTE_MARKER,
                    CACHE_MARKER, AGENT_AUDIT_MARKER);
            // BASE 授权内容按原样保留（逐表行数之外再做内容抽查）。
            BackupSecurityFixture.assertTreeContains(db, PROFILE_MARKER);
            BackupSecurityFixture.assertTreeContains(db, RECYCLE_MARKER);
            BackupSecurityFixture.assertTreeContains(db, DRAFT_MARKER);
        } finally {
            snapshot.deleteStaging();
        }
    }

    @Test
    void fullScopeKeepsEveryTableButDropsAlwaysExcludedCacheAndSoftDeletedRows() throws Exception {
        Path live = fixture.workspaceDir.resolve("fitness_analyzer.db");
        Map<String, Long> liveCounts = tableCounts(live);
        long liveSoftDeletedMemory = scalar(live,
                "SELECT COUNT(*) FROM agent_memory WHERE deleted_at IS NOT NULL");
        long liveSoftDeletedPhotos = scalar(live,
                "SELECT COUNT(*) FROM progress_photo WHERE deleted_at IS NOT NULL");
        assertTrue(liveSoftDeletedMemory > 0 && liveSoftDeletedPhotos > 0,
                "夹具必须包含软删除记忆/照片行，才能证明它们不会复活");

        BackupSnapshotService.BackupSnapshot snapshot = fixture.snapshot(
                new BackupScope(true, true, true));
        try {
            Path db = snapshot.databaseFile();
            Map<String, Long> snapCounts = tableCounts(db);
            assertEquals(liveCounts.keySet(), snapCounts.keySet());
            for (String table : liveCounts.keySet()) {
                long expected = liveCounts.get(table);
                if ("analysis_dataset_snapshot".equals(table)) {
                    expected = 0L;
                } else if (SOFT_DELETE_TABLES.contains(table)) {
                    long softDeleted = "agent_memory".equals(table)
                            ? liveSoftDeletedMemory : liveSoftDeletedPhotos;
                    expected -= softDeleted;
                }
                assertEquals(expected, snapCounts.get(table),
                        "全量范围表策略不符：" + table);
            }
            BackupSecurityFixture.assertTreeContains(db, CHAT_MARKER);
            BackupSecurityFixture.assertTreeContains(db, MEMORY_MARKER);
            BackupSecurityFixture.assertTreeContains(db, PHOTO_NOTE_MARKER);
            BackupSecurityFixture.assertTreeContains(db, PROFILE_MARKER);
            BackupSecurityFixture.assertTreeContains(db, RECYCLE_MARKER);
            BackupSecurityFixture.assertTreeContains(db, DRAFT_MARKER);
            // 同时授权 AI 聊天 + Agent 记忆时，Agent 工具审计参数属于已授权 AI 范围。
            BackupSecurityFixture.assertTreeContains(db, AGENT_AUDIT_MARKER);
            BackupSecurityFixture.assertTreeFreeOf(db, CACHE_MARKER,
                    DELETED_MEMORY_MARKER, DELETED_PHOTO_NOTE_MARKER);
        } finally {
            snapshot.deleteStaging();
        }
    }

    // ---------------------------------------------------------------- helpers

    private static Map<String, Long> tableCounts(Path database) throws Exception {
        Map<String, Long> counts = new LinkedHashMap<>();
        try (Connection connection = BackupSecurityFixture.open(database);
             Statement statement = connection.createStatement();
             ResultSet tables = statement.executeQuery(
                     "SELECT name FROM sqlite_master WHERE type='table' "
                             + "AND name NOT LIKE 'sqlite_%' ORDER BY name")) {
            while (tables.next()) {
                String table = tables.getString(1);
                try (Statement count = connection.createStatement();
                     ResultSet result = count.executeQuery(
                             "SELECT COUNT(*) FROM \"" + table.replace("\"", "\"\"") + "\"")) {
                    counts.put(table, result.next() ? result.getLong(1) : 0L);
                }
            }
        }
        return counts;
    }

    private static long scalar(Path database, String sql) throws Exception {
        try (Connection connection = BackupSecurityFixture.open(database);
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            return result.next() ? result.getLong(1) : 0L;
        }
    }
}
