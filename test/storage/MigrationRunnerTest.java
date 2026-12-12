package storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.migration.Migration;
import storage.migration.MigrationRunner;
import storage.migration.MigrationVerifier;
import util.SimpleJson;
import util.StoragePaths;

/**
 * v7 -> v11 迁移与迁移框架回归（M2 DB-01 + EX-01 + M3 PH-01 + M4 MEM-01）。
 *
 * <p>真实临时 SQLite 覆盖：</p>
 * <ul>
 *   <li>v7 样本库（计划/会话/组/饮食/身体/日程/AI 对话/模板）升级 v10：行数与关键字段保留、
 *       uuid 回填非空唯一、默认档案、每个计划 v1 快照、planned_workout 新列默认值、
 *       migration_log 报告、v8/v9/v10 迁移前备份、二次初始化幂等；</li>
 *   <li>v9 动作库：1154 个内置动作入库、常用 100 教学/英文名、历史名称 exercise_id 回填；</li>
 *   <li>v10 照片索引：progress_photo 表/索引存在、迁移不伪造照片行；</li>
 *   <li>v11 Agent 记忆：agent_memory 表/唯一索引存在、迁移不伪造记忆行；</li>
 *   <li>注入必然失败的 v12 迁移：演练在复制库失败，真实库 user_version/数据不变，
 *       迁移前备份保留、无成功日志、演练临时文件清理；</li>
 *   <li>空库直接建出 v11 结构，planned_workout 直接 INSERT 也由触发器补 uuid，verify 通过；</li>
 *   <li>存储接线：计划/会话/组写入稳定 uuid，旧行读取时生成并回写一次；</li>
 *   <li>verify：正常通过；人为制造孤儿会话与重复 uuid 时报错。</li>
 * </ul>
 */
class MigrationRunnerTest {

    private static final String DEFAULT_PROFILE_ID = Database.DEFAULT_PROFILE_ID;

    /** v7 样本库里各表的预期行数（迁移前后必须一致）。 */
    private static final Map<String, Integer> EXPECTED_V7_COUNTS = expectedV7Counts();

    @TempDir
    Path tempDir;

    private Path dataDir;

    @BeforeEach
    void setUp() throws Exception {
        dataDir = tempDir.resolve("data");
        Files.createDirectories(dataDir);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("v7 样本升级 v8：行数/关键字段保留、uuid 回填、默认档案、v1 快照、备份、日志与幂等")
    void migratesV7SampleDatabaseToV8() throws Exception {
        Path databaseFile = dataDir.resolve("fitness_analyzer.db");
        createV7SampleDatabase(databaseFile);
        writeLegacyPlanFile();
        Map<String, Integer> countsBefore = tableCounts(databaseFile);
        assertEquals(EXPECTED_V7_COUNTS, countsBefore, "样本库行数应与预期一致");

        Database.initialize();

        assertTrue(Database.SCHEMA_VERSION >= 11);
        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion());

        // 迁移前备份：仍在 v7 结构，且带着迁移前数据。
        Path backup = latestMigrationBackup("pre-v8-");
        assertNotNull(backup, "迁移前应生成 pre-v8 一致性快照");
        assertEquals(7, userVersion(backup), "备份应保存迁移前的 v7 结构");
        assertEquals(2, tableRowCount(backup, "training_plan"), "备份应带迁移前数据");

        Path v9Backup = latestMigrationBackup("pre-v9-");
        assertNotNull(v9Backup, "v9 迁移前应生成 pre-v9 一致性快照");
        assertEquals(8, userVersion(v9Backup), "v9 备份应保存动作库迁移前的 v8 结构");

        Path v10Backup = latestMigrationBackup("pre-v10-");
        assertNotNull(v10Backup, "v10 迁移前应生成 pre-v10 一致性快照");
        assertEquals(9, userVersion(v10Backup), "v10 备份应保存照片库迁移前的 v9 结构");

        Path v11Backup = latestMigrationBackup("pre-v11-");
        assertNotNull(v11Backup, "v11 迁移前应生成 pre-v11 一致性快照");
        assertEquals(10, userVersion(v11Backup), "v11 备份应保存记忆迁移前的 v10 结构");

        try (Connection connection = Database.getConnection()) {
            // 行数一致
            for (Map.Entry<String, Integer> expected : EXPECTED_V7_COUNTS.entrySet()) {
                assertEquals(expected.getValue().intValue(), tableRowCount(connection, expected.getKey()),
                        "迁移后行数应保持一致：" + expected.getKey());
            }
            // 关键字段保留
            Map<String, Object> session = rows(connection,
                    "SELECT title, duration, total_volume, status, client_id, zone_id, revision"
                            + " FROM training_session WHERE id = 1").get(0);
            assertEquals("旧会话", stringValue(session, "title"));
            assertEquals(45, intValue(session, "duration"));
            assertEquals(1234.5, doubleValue(session, "total_volume"), 1e-9);
            assertEquals("COMPLETED", stringValue(session, "status"));
            assertEquals("client-legacy-1", stringValue(session, "client_id"));
            assertEquals("Asia/Shanghai", stringValue(session, "zone_id"));
            assertEquals(3, intValue(session, "revision"));
            Map<String, Object> set = rows(connection,
                    "SELECT weight, reps, rpe, rir, rest_seconds, failed, client_id"
                            + " FROM training_set WHERE id = 1").get(0);
            assertEquals(100.5, doubleValue(set, "weight"), 1e-9);
            assertEquals(5, intValue(set, "reps"));
            assertEquals(8.0, doubleValue(set, "rpe"), 1e-9);
            assertEquals(2.0, doubleValue(set, "rir"), 1e-9);
            assertEquals(90, intValue(set, "rest_seconds"));
            assertEquals("set-client-1", stringValue(set, "client_id"));
            Map<String, Object> diet = rows(connection,
                    "SELECT name, calories, basis, portion_grams FROM diet_entry WHERE id = 1").get(0);
            assertEquals("燕麦", stringValue(diet, "name"));
            assertEquals(300.0, doubleValue(diet, "calories"), 1e-9);
            assertEquals("PER_100G", stringValue(diet, "basis"));
            assertEquals(50.0, doubleValue(diet, "portion_grams"), 1e-9);
            assertEquals(70.0, doubleValue(rows(connection,
                    "SELECT weight FROM body_data WHERE id = 1").get(0), "weight"), 1e-9);
            assertEquals(1, tableRowCount(connection, "ai_conversation"));
            assertEquals(2, tableRowCount(connection, "ai_message"));

            // 默认档案（固定 UUID）与 profile_id 回填
            assertEquals(1, count(connection, "SELECT COUNT(*) FROM profile WHERE id = ?",
                    DEFAULT_PROFILE_ID));
            for (String table : List.of("training_plan", "training_session", "diet_entry",
                    "body_data", "planned_workout")) {
                assertEquals(0, count(connection, "SELECT COUNT(*) FROM " + table
                        + " WHERE profile_id IS NULL OR profile_id <> ?", DEFAULT_PROFILE_ID),
                        table + " 的旧行应回填默认档案");
            }

            // uuid 非空、唯一、格式正确
            for (String table : MigrationVerifier.UUID_TABLES) {
                assertUuidComplete(connection, table);
            }
            for (String index : List.of("ux_training_plan_uuid", "ux_training_session_uuid",
                    "ux_training_set_uuid", "ux_diet_entry_uuid", "ux_body_data_uuid",
                    "ux_template_uuid", "ux_planned_workout_uuid",
                    "idx_recommendation_profile_status", "idx_session_profile_date")) {
                assertTrue(indexExists(connection, index), "缺少 v8 索引：" + index);
            }

            // planned_workout 新列：旧行保留 null 快照，state/revision 用默认值。
            Map<String, Object> workout = rows(connection,
                    "SELECT uuid, profile_id, plan_version_id, prescription_json, state, revision"
                            + " FROM planned_workout WHERE name = ?", "腿部日").get(0);
            assertEquals(36, stringValue(workout, "uuid").length());
            assertEquals(DEFAULT_PROFILE_ID, stringValue(workout, "profile_id"));
            assertNull(workout.get("plan_version_id"), "旧日程快照应为 NULL 而不是伪造值");
            assertNull(workout.get("prescription_json"), "旧日程处方应为 NULL 而不是伪造值");
            assertEquals("PLANNED", stringValue(workout, "state"));
            assertEquals(1, intValue(workout, "revision"));

            // 每个已有计划一个 v1 快照，结构可被 SimpleJson 解析。
            assertEquals(2, tableRowCount(connection, "plan_version"));
            assertSnapshot(connection, "迁移计划A", 2);
            assertSnapshot(connection, "迁移计划B", 0);
            assertSquatSnapshotDetails(connection);

            // migration_log 成功记录 + 报告 JSON
            List<Map<String, Object>> logs = rows(connection,
                    "SELECT name, applied_at, status, report_json FROM migration_log WHERE version = 8");
            assertEquals(1, logs.size(), "v8 应恰好有一条迁移日志");
            Map<String, Object> log = logs.get(0);
            assertEquals("v8-domain", stringValue(log, "name"));
            assertEquals("SUCCESS", stringValue(log, "status"));
            assertNotNull(log.get("applied_at"));
            Map<String, Object> report = SimpleJson.asObject(
                    SimpleJson.parse(stringValue(log, "report_json")));
            assertEquals(7.0, SimpleJson.number(report, "fromVersion", -1), 1e-9);
            assertEquals(8.0, SimpleJson.number(report, "toVersion", -1), 1e-9);
            assertEquals(2.0, SimpleJson.number(report, "planVersionSnapshots", -1), 1e-9);
            assertEquals(1.0, SimpleJson.number(report, "profileRows", -1), 1e-9);
            assertEquals(0.0, SimpleJson.number(report, "orphanRows", -1), 1e-9);
            assertEquals(0.0, SimpleJson.number(report, "duplicateUuidRows", -1), 1e-9);
            Map<String, Object> uuidNullsAfter = SimpleJson.asObject(report.get("uuidNullsAfter"));
            for (String table : MigrationVerifier.UUID_TABLES) {
                assertEquals(0.0, SimpleJson.number(uuidNullsAfter, table, -1), 1e-9,
                        "报告应显示迁移后 uuid 无空值：" + table);
            }
            Map<String, Object> tableRowsAfter = SimpleJson.asObject(report.get("tableRowsAfter"));
            assertEquals(2.0, SimpleJson.number(tableRowsAfter, "training_plan", -1), 1e-9);
            assertEquals(2.0, SimpleJson.number(tableRowsAfter, "training_session", -1), 1e-9);

            // 文件式存储核验：旧 training_plans.dat 只报告事实，不自动迁移/改名。
            Map<String, Object> fileStore = SimpleJson.asObject(report.get("fileStore"));
            Map<String, Object> planFile = SimpleJson.asObject(fileStore.get("planFile"));
            assertEquals(Boolean.TRUE, planFile.get("exists"), "报告应记录旧计划文件存在");
            assertEquals(2.0, SimpleJson.number(planFile, "legacyEntryCount", -1), 1e-9,
                    "报告应记录旧计划文件中的计划数");
            assertEquals(Boolean.TRUE, fileStore.get("legacyPlanCountMatchesDb"));
            assertTrue(Files.isRegularFile(StoragePaths.planFile()),
                    "迁移报告只读核验旧文件，不应自动导入或改名");

            String planUuid = text(connection,
                    "SELECT uuid FROM training_plan WHERE name = ?", "迁移计划A");

            // 二次初始化幂等：版本不变、数据不丢、uuid 不重生成、日志不重复。
            Database.resetForTesting();
            Database.initialize();
            assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion());
            assertEquals(planUuid, text(connection,
                    "SELECT uuid FROM training_plan WHERE name = ?", "迁移计划A"),
                    "二次初始化不应重新生成 uuid");
            assertEquals(1, count(connection,
                    "SELECT COUNT(*) FROM migration_log WHERE version = ?", 8));
            assertEquals(2, tableRowCount(connection, "plan_version"));
            assertEquals(1, tableRowCount(connection, "profile"));
            for (Map.Entry<String, Integer> expected : EXPECTED_V7_COUNTS.entrySet()) {
                assertEquals(expected.getValue().intValue(), tableRowCount(connection, expected.getKey()),
                        "二次初始化后行数不变：" + expected.getKey());
            }
        }
    }

    @Test
    @DisplayName("演练失败：真实库 user_version/数据不变、备份保留、无成功日志、演练临时库清理")
    void rehearsalFailureLeavesRealDatabaseUntouched() throws Exception {
        createV7SampleDatabase(dataDir.resolve("fitness_analyzer.db"));
        Database.initialize();
        Map<String, Integer> countsBefore = EXPECTED_V7_COUNTS;
        String planUuid = withConnection(connection -> text(connection,
                "SELECT uuid FROM training_plan WHERE name = ?", "迁移计划A"));

        StorageException failure = assertThrows(StorageException.class, () -> {
            try (Connection connection = Database.getConnection()) {
                MigrationRunner.run(connection, List.of(new FailingMigration()));
            }
        });
        assertTrue(failure.getMessage().contains("演练"), "失败信息应说明演练阶段：" + failure.getMessage());

        // 真实库：版本与数据不变，演练建的表没有泄漏进来，也没有 v12 成功日志。
        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion());
        try (Connection connection = Database.getConnection()) {
            for (Map.Entry<String, Integer> expected : countsBefore.entrySet()) {
                assertEquals(expected.getValue().intValue(), tableRowCount(connection, expected.getKey()),
                        "演练失败不应改动真实数据：" + expected.getKey());
            }
            assertEquals(planUuid, text(connection,
                    "SELECT uuid FROM training_plan WHERE name = ?", "迁移计划A"));
            assertFalse(tableExists(connection, "v99_probe"), "演练创建的表不应出现在真实库");
            assertEquals(0, count(connection,
                    "SELECT COUNT(*) FROM migration_log WHERE version = ?",
                    Database.SCHEMA_VERSION + 1),
                    "失败版本不应有成功日志");
        }

        // 迁移前备份保留，且是迁移前结构 + 迁移前数据。
        Path backup = latestMigrationBackup("pre-v" + (Database.SCHEMA_VERSION + 1) + "-");
        assertNotNull(backup, "失败也应保留迁移前备份");
        assertEquals(Database.SCHEMA_VERSION, userVersion(backup));
        assertEquals(2, tableRowCount(backup, "training_plan"));

        // 演练临时库已清理（只剩正式快照）。
        assertTrue(rehearsalFiles().isEmpty(), "演练临时库应被清理：" + rehearsalFiles());
    }

    @Test
    @DisplayName("真实库执行失败：DDL 事务回滚、保留备份、写 FAILED 日志、user_version 不变")
    void realApplyFailureRollsBackAndRecordsFailure() throws Exception {
        createV7SampleDatabase(dataDir.resolve("fitness_analyzer.db"));
        Database.initialize();
        String planUuid = withConnection(connection -> text(connection,
                "SELECT uuid FROM training_plan WHERE name = ?", "迁移计划A"));

        StorageException failure = assertThrows(StorageException.class, () -> {
            try (Connection connection = Database.getConnection()) {
                MigrationRunner.run(connection, List.of(new FailOnlyOnRealMigration()));
            }
        });
        assertTrue(failure.getMessage().contains("已回滚"),
                "真实库失败应回滚并说明：" + failure.getMessage());

        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion(),
                "失败版本不应推进 user_version");
        try (Connection connection = Database.getConnection()) {
            for (Map.Entry<String, Integer> expected : EXPECTED_V7_COUNTS.entrySet()) {
                assertEquals(expected.getValue().intValue(), tableRowCount(connection, expected.getKey()),
                        "真实库失败不应留下部分迁移：" + expected.getKey());
            }
            assertEquals(planUuid, text(connection,
                    "SELECT uuid FROM training_plan WHERE name = ?", "迁移计划A"));
            assertFalse(tableExists(connection, "v12_partial"),
                    "事务回滚应撤销迁移中创建的表");
            List<Map<String, Object>> logs = rows(connection,
                    "SELECT status FROM migration_log WHERE version = ?",
                    Database.SCHEMA_VERSION + 1);
            assertEquals(1, logs.size(), "失败版本应留下一条失败记录");
            assertEquals("FAILED", stringValue(logs.get(0), "status"));
        }

        Path backup = latestMigrationBackup("pre-v" + (Database.SCHEMA_VERSION + 1) + "-");
        assertNotNull(backup, "真实库失败也应保留迁移前备份");
        assertEquals(Database.SCHEMA_VERSION, userVersion(backup));
    }

    @Test
    @DisplayName("空库直接建 v11：v8 表列 + v9 动作库 + v10 照片索引 + v11 记忆 + verify 通过")
    void freshDatabaseCreatesLatestSchemaDirectly() throws Exception {
        Database.initialize();

        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion());
        try (Connection connection = Database.getConnection()) {
            for (String table : List.of("profile", "plan_version", "cycle", "recommendation",
                    "action_proposal", "audit_event", "migration_log")) {
                assertTrue(tableExists(connection, table), "应创建 v8 表：" + table);
            }
            for (String table : List.of("exercise", "exercise_alias", "exercise_muscle",
                    "exercise_alternative", "exercise_guide")) {
                assertTrue(tableExists(connection, table), "应创建 v9 表：" + table);
            }
            assertEquals(1154, count(connection,
                    "SELECT COUNT(*) FROM exercise WHERE source = 'BUILTIN'"),
                    "v9 应写入 1154 个内置动作");
            assertEquals(1, count(connection,
                    "SELECT COUNT(*) FROM migration_log WHERE version = ? AND status = ?", 9,
                    "SUCCESS"), "v9 应有成功迁移日志");
            assertEquals(1, count(connection, "SELECT COUNT(*) FROM profile WHERE id = ?",
                    DEFAULT_PROFILE_ID));
            assertEquals(1, count(connection,
                    "SELECT COUNT(*) FROM migration_log WHERE version = ? AND status = ?", 8, "SUCCESS"));

            // v10：照片索引表与索引存在，且迁移有成功日志，且不伪造照片行。
            assertTrue(tableExists(connection, "progress_photo"), "应创建 v10 表：progress_photo");
            assertTrue(indexExists(connection, "idx_progress_photo_date"),
                    "v10 应创建时间轴索引");
            assertTrue(indexExists(connection, "idx_progress_photo_view"), "v10 应创建视角索引");
            assertEquals(1, count(connection,
                    "SELECT COUNT(*) FROM migration_log WHERE version = ? AND status = ?", 10,
                    "SUCCESS"), "v10 应有成功迁移日志");
            assertEquals(0, count(connection, "SELECT COUNT(*) FROM progress_photo"),
                    "迁移只建索引结构，不应伪造照片行");

            // v11：Agent 记忆表与唯一索引存在，迁移有成功日志，且不伪造记忆行。
            assertTrue(tableExists(connection, "agent_memory"), "应创建 v11 表：agent_memory");
            assertTrue(indexExists(connection, "ux_agent_memory_profile_category_key"),
                    "v11 应创建记忆唯一索引");
            assertTrue(indexExists(connection, "idx_agent_memory_profile_updated"),
                    "v11 应创建记忆档案索引");
            assertEquals(1, count(connection,
                    "SELECT COUNT(*) FROM migration_log WHERE version = ? AND status = ?", 11,
                    "SUCCESS"), "v11 应有成功迁移日志");
            assertEquals(0, count(connection, "SELECT COUNT(*) FROM agent_memory"),
                    "迁移只建结构，不应伪造记忆行");

            // 旧 service 直接 INSERT planned_workout（不带 uuid）也应由触发器补 uuid。
            insert(connection,
                    "INSERT INTO planned_workout (plan_name, workout_date, name) VALUES (?, ?, ?)",
                    "新计划", "2026-12-01", "新日程");
            Map<String, Object> workout = rows(connection,
                    "SELECT uuid, profile_id, state, revision FROM planned_workout WHERE name = ?",
                    "新日程").get(0);
            assertEquals(36, stringValue(workout, "uuid").length(), "触发器应补 36 位 uuid");
            assertEquals(DEFAULT_PROFILE_ID, stringValue(workout, "profile_id"));
            assertEquals("PLANNED", stringValue(workout, "state"));
            assertEquals(1, intValue(workout, "revision"));

            assertTrue(MigrationVerifier.verify(connection).isEmpty(),
                    () -> "空库迁移后 verify 应通过：" + MigrationVerifier.verify(connection));
        }
    }

    @Test
    @DisplayName("存储接线：计划/会话/组写入稳定 uuid，旧行读取时生成并回写一次")
    void storageWritesStableUuids() throws Exception {
        Database.initialize();

        DatabaseTrainingPlanStorage planStorage = new DatabaseTrainingPlanStorage();
        TrainingPlan plan = new TrainingPlan("稳定 ID 计划");
        plan.addExercise(new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
        planStorage.savePlanDefinition(plan);
        assertNotNull(plan.getUuid(), "保存新计划应写稳定 uuid");

        TrainingPlan loaded = planStorage.loadPlanDefinition("稳定 ID 计划");
        assertNotNull(loaded);
        assertEquals(plan.getUuid(), loaded.getUuid(), "读取计划应拿到同一个 uuid");

        // 模拟旧数据（uuid 为 NULL）：读取时生成并回写，之后读到同一个值。
        try (Connection connection = Database.getConnection()) {
            insert(connection, "UPDATE training_plan SET uuid = NULL WHERE name = ?", "稳定 ID 计划");
        }
        TrainingPlan firstRead = planStorage.loadPlanDefinition("稳定 ID 计划");
        assertNotNull(firstRead.getUuid(), "旧计划读取时应补 uuid");
        TrainingPlan secondRead = planStorage.loadPlanDefinition("稳定 ID 计划");
        assertEquals(firstRead.getUuid(), secondRead.getUuid(), "补写后再次读取应稳定");

        TrainingSession session = new TrainingSession(LocalDate.of(2026, 12, 2));
        session.addRecord(new TrainingRecord(plan.getExercises().get(0), 80.0, 8, 2, 7.0, 0.0));
        TrainingSessionStorage sessionStorage = new TrainingSessionStorage();
        int sessionId = sessionStorage.saveSession(plan, session);
        assertTrue(sessionId > 0);
        assertNotNull(session.getUuid(), "保存新会话应写稳定 uuid");

        TrainingSession loadedSession = sessionStorage.loadSession(plan, LocalDate.of(2026, 12, 2));
        assertNotNull(loadedSession);
        assertEquals(session.getUuid(), loadedSession.getUuid());
        assertEquals(DEFAULT_PROFILE_ID, loadedSession.getProfileId());
        TrainingSet loadedSet = loadedSession.getRecords().get(0).getSets().get(0);
        assertNotNull(loadedSet.getUuid(), "训练组应有持久 uuid");
        assertEquals(36, loadedSet.getUuid().length());

        // 同一天再次保存（更新路径）不应改变会话 uuid。
        String sessionUuid = session.getUuid();
        sessionStorage.saveSession(plan, session);
        assertEquals(sessionUuid, sessionStorage.loadSession(plan, LocalDate.of(2026, 12, 2)).getUuid());

        try (Connection connection = Database.getConnection()) {
            for (String table : List.of("training_plan", "training_session", "training_set")) {
                assertUuidComplete(connection, table);
            }
            assertEquals(0, count(connection,
                    "SELECT COUNT(*) FROM training_session WHERE profile_id IS NULL"));
        }
    }

    @Test
    @DisplayName("verify：正常库通过；人为制造孤儿会话与重复 uuid 时报错")
    void verifyDetectsOrphansAndDuplicateUuids() throws Exception {
        createV7SampleDatabase(dataDir.resolve("fitness_analyzer.db"));
        Database.initialize();

        try (Connection connection = Database.getConnection()) {
            assertTrue(MigrationVerifier.verify(connection).isEmpty(),
                    () -> "迁移后 verify 应通过：" + MigrationVerifier.verify(connection));

            // 孤儿会话：training_session.plan_id 没有声明外键，可以插入指向不存在计划的行。
            insert(connection,
                    "INSERT INTO training_session (user_id, plan_id, training_date, uuid) VALUES (?, ?, ?, ?)",
                    1, 999999, "2026-11-01", UUID.randomUUID().toString());
            List<String> orphanProblems = MigrationVerifier.verify(connection);
            assertTrue(orphanProblems.stream().anyMatch(problem -> problem.contains("孤儿")),
                    "verify 应报告孤儿数据：" + orphanProblems);
            insert(connection, "DELETE FROM training_session WHERE plan_id = ?", 999999);

            // 重复 uuid：先删部分唯一索引，再把两个计划改成同一个 uuid。
            try (Statement statement = connection.createStatement()) {
                statement.execute("DROP INDEX ux_training_plan_uuid");
            }
            insert(connection,
                    "UPDATE training_plan SET uuid = (SELECT uuid FROM training_plan WHERE name = ?)"
                            + " WHERE name = ?",
                    "迁移计划A", "迁移计划B");
            List<String> duplicateProblems = MigrationVerifier.verify(connection);
            assertTrue(duplicateProblems.stream().anyMatch(problem -> problem.contains("重复 uuid")),
                    "verify 应报告重复 uuid：" + duplicateProblems);
        }
    }

    @Test
    @DisplayName("迁移前既有孤儿不阻断 v8/v9/v10/v11：原行保留、报告告警、严格复验仍可诊断")
    void preExistingOrphansAreToleratedButReported() throws Exception {
        Path databaseFile = dataDir.resolve("fitness_analyzer.db");
        createV7SampleDatabase(databaseFile);
        // 模拟真实用户旧库里的历史孤儿：会话指向已删除计划、记录/组指向不存在的会话/记录。
        try (Connection raw = DriverManager.getConnection(jdbcUrl(databaseFile))) {
            insert(raw, "INSERT INTO training_session (user_id, plan_id, training_date, title)"
                    + " VALUES (?, ?, ?, ?)", 1, 999999, "2026-11-01", "孤儿会话");
            insert(raw, "INSERT INTO training_record (session_id, exercise_name) VALUES (?, ?)",
                    999999, "深蹲");
            insert(raw, "INSERT INTO training_set (record_id, set_order, weight, reps, warmup)"
                    + " VALUES (?, ?, ?, ?, ?)", 999999, 1, 60.0, 8, 0);
        }

        Database.initialize();

        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion(),
                "既有孤儿不应阻断 v7→v11 迁移");
        try (Connection connection = Database.getConnection()) {
            assertEquals(3, tableRowCount(connection, "training_session"), "孤儿会话应原样保留");
            assertEquals(3, tableRowCount(connection, "training_record"), "孤儿记录应原样保留");
            assertEquals(4, tableRowCount(connection, "training_set"), "孤儿组应原样保留（样本 3 + 孤儿 1）");
            assertEquals(1, count(connection,
                    "SELECT COUNT(*) FROM migration_log WHERE version = ? AND status = ?", 8, "SUCCESS"));
            assertEquals(1, count(connection,
                    "SELECT COUNT(*) FROM migration_log WHERE version = ? AND status = ?", 9, "SUCCESS"));

            // 迁移报告写入“迁移前已存在”告警，保留审计痕迹。
            Map<String, Object> report = SimpleJson.asObject(SimpleJson.parse(text(connection,
                    "SELECT report_json FROM migration_log WHERE version = ?", 8)));
            List<Object> warnings = SimpleJson.asArray(report.get("warnings"));
            assertTrue(warnings.stream().map(String::valueOf)
                            .anyMatch(warning -> warning.contains("迁移前已存在")),
                    "迁移报告应记录迁移前孤儿告警：" + warnings);

            // 严格复验仍能诊断孤儿，不因迁移放行而静默。
            List<String> problems = MigrationVerifier.verify(connection);
            assertTrue(problems.stream().anyMatch(problem -> problem.contains("孤儿")),
                    "严格复验应仍报告孤儿：" + problems);
        }
    }

    // ---- 样本库 ----

    private static Map<String, Integer> expectedV7Counts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        counts.put("training_plan", 2);
        counts.put("training_session", 2);
        counts.put("training_record", 2);
        counts.put("training_set", 3);
        counts.put("plan_exercise", 2);
        counts.put("plan_set", 3);
        counts.put("diet_entry", 2);
        counts.put("body_data", 2);
        counts.put("planned_workout", 2);
        counts.put("planned_workout_exercise", 3);
        counts.put("template", 1);
        counts.put("template_exercise", 1);
        counts.put("ai_conversation", 1);
        counts.put("ai_message", 2);
        return counts;
    }

    /** 按 v7 真实结构建最小样本库（只建带数据的表；其余表由 createSchema 建空表）。 */
    private static void createV7SampleDatabase(Path databaseFile) throws Exception {
        try (Connection connection = DriverManager.getConnection(jdbcUrl(databaseFile))) {
            try (Statement statement = connection.createStatement()) {
                for (String ddl : V7_TABLES) {
                    statement.execute(ddl);
                }
                statement.execute("PRAGMA user_version = 7");
            }
            insert(connection, "INSERT INTO training_plan (name, description) VALUES (?, ?)",
                    "迁移计划A", "v7 样本");
            insert(connection, "INSERT INTO training_plan (name, description) VALUES (?, ?)",
                    "迁移计划B", null);
            insert(connection, "INSERT INTO plan_exercise (plan_id, sort_order, name, muscle_group,"
                    + " exercise_type) VALUES (?, ?, ?, ?, ?)", 1, 1, "深蹲", "LEGS", "WEIGHTED");
            insert(connection, "INSERT INTO plan_exercise (plan_id, sort_order, name, muscle_group,"
                    + " exercise_type) VALUES (?, ?, ?, ?, ?)", 1, 2, "卧推", "CHEST", "WEIGHTED");
            insert(connection, "INSERT INTO plan_set (plan_id, exercise_name, set_order, weight, reps,"
                    + " warmup, rpe, rir, rest_seconds, failed) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    1, "深蹲", 1, 100.5, 5, 0, 8.0, 2.0, 90, 0);
            insert(connection, "INSERT INTO plan_set (plan_id, exercise_name, set_order, weight, reps,"
                    + " warmup, rpe, rir, rest_seconds, failed) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    1, "深蹲", 2, 102.5, 5, 0, 9.0, 1.0, 120, 1);
            insert(connection, "INSERT INTO plan_set (plan_id, exercise_name, set_order, weight, reps,"
                    + " warmup, rpe, rir, rest_seconds, failed) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    1, "卧推", 1, 60.0, 10, 1, 7.0, null, 60, 0);
            insert(connection, "INSERT INTO training_session (user_id, plan_id, training_date, title,"
                    + " duration, total_volume, client_id, status, local_started_at, ended_at,"
                    + " zone_id, revision) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    1, 1, "2026-10-01", "旧会话", 45, 1234.5, "client-legacy-1", "COMPLETED",
                    "2026-10-01T09:00:00", "2026-10-01T10:00:00", "Asia/Shanghai", 3);
            insert(connection, "INSERT INTO training_session (user_id, plan_id, training_date, title,"
                    + " duration, total_volume, client_id, status, local_started_at, ended_at,"
                    + " zone_id, revision) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    1, 2, "2026-10-02", "第二会话", 30, 500.0, null, "ABANDONED", null, null,
                    null, 2);
            insert(connection, "INSERT INTO training_record (session_id, exercise_name, rpe, velocity,"
                    + " rest_seconds) VALUES (?, ?, ?, ?, ?)", 1, "深蹲", 8.0, 0.5, 90);
            insert(connection, "INSERT INTO training_record (session_id, exercise_name, rpe, velocity,"
                    + " rest_seconds) VALUES (?, ?, ?, ?, ?)", 2, "卧推", 7.0, 0.0, 60);
            insert(connection, "INSERT INTO training_set (record_id, set_order, weight, reps, warmup,"
                    + " rpe, rir, rest_seconds, failed, client_id, state, revision, completed_at)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    1, 1, 100.5, 5, 0, 8.0, 2.0, 90, 0, "set-client-1", "COMPLETED", 1, null);
            insert(connection, "INSERT INTO training_set (record_id, set_order, weight, reps, warmup,"
                    + " rpe, rir, rest_seconds, failed, client_id, state, revision, completed_at)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    1, 2, 102.5, 5, 0, 9.0, 1.0, 120, 1, null, "COMPLETED", 1, null);
            insert(connection, "INSERT INTO training_set (record_id, set_order, weight, reps, warmup,"
                    + " rpe, rir, rest_seconds, failed, client_id, state, revision, completed_at)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    2, 1, 60.0, 10, 1, 7.0, null, 60, 0, null, "COMPLETED", 1, null);
            insert(connection, "INSERT INTO diet_entry (entry_date, meal, name, calories, protein,"
                    + " carbs, fat, basis, portion_grams, completeness, provenance)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    "2026-10-01", "BREAKFAST", "燕麦", 300.0, 10.0, 50.0, 6.0, "PER_100G", 50.0,
                    "PARTIAL", null);
            insert(connection, "INSERT INTO diet_entry (entry_date, meal, name, calories, protein,"
                    + " carbs, fat, basis, portion_grams, completeness, provenance)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    "2026-10-02", "LUNCH", "鸡胸肉", 165.0, 31.0, 0.0, 3.6, null, null, null, null);
            insert(connection, "INSERT INTO body_data (user_id, date, height, weight, body_fat, bicep,"
                    + " forearm, chest, waist, hip, thigh, calf, neck)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    1, "2026-10-01", 175.0, 70.0, 18.5, 35.0, 28.0, 100.0, 80.0, 95.0, 55.0, 38.0, 38.0);
            insert(connection, "INSERT INTO body_data (user_id, date, height, weight, body_fat, bicep,"
                    + " forearm, chest, waist, hip, thigh, calf, neck)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    1, "2026-10-02", null, 71.0, null, null, null, null, null, null, null, null, null);
            insert(connection, "INSERT INTO planned_workout (plan_name, workout_date, name, focus)"
                    + " VALUES (?, ?, ?, ?)", "迁移计划A", "2026-10-01", "腿部日", "腿");
            insert(connection, "INSERT INTO planned_workout (plan_name, workout_date, name, focus)"
                    + " VALUES (?, ?, ?, ?)", "迁移计划A", "2026-10-03", "胸部日", "胸");
            insert(connection, "INSERT INTO planned_workout_exercise (workout_id, sort_order, name,"
                    + " sets, reps, rpe, weight) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    1, 1, "深蹲", 4, 5, 8.0, 100.5);
            insert(connection, "INSERT INTO planned_workout_exercise (workout_id, sort_order, name,"
                    + " sets, reps, rpe, weight) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    1, 2, "卧推", 3, 10, 7.0, 60.0);
            insert(connection, "INSERT INTO planned_workout_exercise (workout_id, sort_order, name,"
                    + " sets, reps, rpe, weight) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    2, 1, "卧推", 3, 10, 7.0, 60.0);
            insert(connection, "INSERT INTO template (name, description, template_type, updated_at)"
                    + " VALUES (?, ?, ?, ?)", "旧模板", "旧模板说明", "CUSTOM", "2026-10-01 09:00:00");
            insert(connection, "INSERT INTO template_exercise (template_id, sort_order, name,"
                    + " muscle_group, exercise_type) VALUES (?, ?, ?, ?, ?)",
                    1, 1, "深蹲", "LEGS", "WEIGHTED");
            insert(connection, "INSERT INTO ai_conversation (plan_name, conversation_id, title,"
                    + " updated_at) VALUES (?, ?, ?, ?)", "迁移计划A", "conv-1", "旧对话",
                    "2026-10-01 09:00:00");
            insert(connection, "INSERT INTO ai_message (conversation_pk, sort_order, role, content)"
                    + " VALUES (?, ?, ?, ?)", 1, 1, "user", "你好");
            insert(connection, "INSERT INTO ai_message (conversation_pk, sort_order, role, content)"
                    + " VALUES (?, ?, ?, ?)", 1, 2, "assistant", "收到");
        }
    }

    /** 写一份真实的旧版 training_plans.dat（Java 序列化），用于核验迁移报告的 fileStore 字段。 */
    @SuppressWarnings("deprecation")
    private static void writeLegacyPlanFile() throws Exception {
        TrainingPlan planA = new TrainingPlan("迁移计划A");
        planA.addExercise(new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
        TrainingPlan planB = new TrainingPlan("迁移计划B");
        planB.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        FileTrainingPlanStorage storage = new FileTrainingPlanStorage(StoragePaths.planFile().toString());
        storage.savePlan("迁移计划A", planA);
        storage.savePlan("迁移计划B", planB);
    }

    /** v7 样本表结构：只含迁移与断言用到的列，不带默认值/外键，避免与真实结构耦合过度。 */
    private static final List<String> V7_TABLES = List.of(
            "CREATE TABLE training_plan (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL,"
                    + " description TEXT, created_at TIMESTAMP)",
            "CREATE TABLE plan_exercise (id INTEGER PRIMARY KEY AUTOINCREMENT, plan_id INTEGER NOT NULL"
                    + " REFERENCES training_plan(id) ON DELETE CASCADE,"
                    + " sort_order INTEGER NOT NULL, name TEXT NOT NULL, muscle_group TEXT NOT NULL,"
                    + " exercise_type TEXT NOT NULL)",
            "CREATE TABLE plan_set (id INTEGER PRIMARY KEY AUTOINCREMENT, plan_id INTEGER NOT NULL"
                    + " REFERENCES training_plan(id) ON DELETE CASCADE,"
                    + " exercise_name TEXT NOT NULL, set_order INTEGER NOT NULL, weight REAL NOT NULL,"
                    + " reps INTEGER NOT NULL, warmup INTEGER, rpe REAL, rir REAL,"
                    + " rest_seconds INTEGER, failed INTEGER)",
            "CREATE TABLE training_session (id INTEGER PRIMARY KEY AUTOINCREMENT, user_id INTEGER,"
                    + " plan_id INTEGER, training_date DATE, title TEXT, duration INTEGER,"
                    + " total_volume REAL, client_id TEXT, status TEXT, local_started_at TEXT,"
                    + " ended_at TEXT, zone_id TEXT, revision INTEGER)",
            "CREATE TABLE training_record (id INTEGER PRIMARY KEY AUTOINCREMENT, session_id INTEGER"
                    + " REFERENCES training_session(id) ON DELETE CASCADE, exercise_name TEXT,"
                    + " rpe REAL, velocity REAL, rest_seconds INTEGER)",
            "CREATE TABLE training_set (id INTEGER PRIMARY KEY AUTOINCREMENT, record_id INTEGER"
                    + " REFERENCES training_record(id) ON DELETE CASCADE,"
                    + " set_order INTEGER, weight REAL, reps INTEGER, warmup INTEGER, rpe REAL,"
                    + " rir REAL, rest_seconds INTEGER, failed INTEGER, client_id TEXT, state TEXT,"
                    + " revision INTEGER, completed_at TEXT)",
            "CREATE TABLE diet_entry (id INTEGER PRIMARY KEY AUTOINCREMENT, entry_date DATE,"
                    + " meal TEXT, name TEXT, calories REAL, protein REAL, carbs REAL, fat REAL,"
                    + " basis TEXT, portion_grams REAL, completeness TEXT, provenance TEXT)",
            "CREATE TABLE body_data (id INTEGER PRIMARY KEY AUTOINCREMENT, user_id INTEGER,"
                    + " date DATE, height REAL, weight REAL, body_fat REAL, bicep REAL, forearm REAL,"
                    + " chest REAL, waist REAL, hip REAL, thigh REAL, calf REAL, neck REAL)",
            "CREATE TABLE planned_workout (id INTEGER PRIMARY KEY AUTOINCREMENT, plan_name TEXT,"
                    + " workout_date DATE, name TEXT, focus TEXT)",
            "CREATE TABLE planned_workout_exercise (id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + " workout_id INTEGER, sort_order INTEGER, name TEXT, sets INTEGER, reps INTEGER,"
                    + " rpe REAL, weight REAL)",
            "CREATE TABLE template (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT,"
                    + " description TEXT, template_type TEXT, updated_at TIMESTAMP)",
            "CREATE TABLE template_exercise (id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + " template_id INTEGER, sort_order INTEGER, name TEXT, muscle_group TEXT,"
                    + " exercise_type TEXT)",
            "CREATE TABLE ai_conversation (id INTEGER PRIMARY KEY AUTOINCREMENT, plan_name TEXT,"
                    + " conversation_id TEXT, title TEXT, updated_at TIMESTAMP)",
            "CREATE TABLE ai_message (id INTEGER PRIMARY KEY AUTOINCREMENT, conversation_pk INTEGER,"
                    + " sort_order INTEGER, role TEXT, content TEXT)");

    // ---- 查询与序列化辅助 ----

    private static void insert(Connection connection, String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, values);
            statement.executeUpdate();
        }
    }

    private static void bind(PreparedStatement statement, Object... values) throws SQLException {
        for (int i = 0; i < values.length; i++) {
            Object value = values[i];
            if (value == null) {
                statement.setNull(i + 1, java.sql.Types.VARCHAR);
            } else if (value instanceof Integer integer) {
                statement.setInt(i + 1, integer);
            } else if (value instanceof Long longValue) {
                statement.setLong(i + 1, longValue);
            } else if (value instanceof Double doubleValue) {
                statement.setDouble(i + 1, doubleValue);
            } else if (value instanceof Boolean booleanValue) {
                statement.setInt(i + 1, booleanValue ? 1 : 0);
            } else {
                statement.setString(i + 1, String.valueOf(value));
            }
        }
    }

    private static int count(Connection connection, String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, values);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private static String text(Connection connection, String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, values);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static List<Map<String, Object>> rows(Connection connection, String sql, Object... values)
            throws SQLException {
        List<Map<String, Object>> result = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, values);
            try (ResultSet rs = statement.executeQuery()) {
                int columns = rs.getMetaData().getColumnCount();
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= columns; i++) {
                        row.put(rs.getMetaData().getColumnLabel(i), rs.getObject(i));
                    }
                    result.add(row);
                }
            }
        }
        return result;
    }

    private static int intValue(Map<String, Object> row, String column) {
        Object value = row.get(column);
        return value == null ? 0 : ((Number) value).intValue();
    }

    private static double doubleValue(Map<String, Object> row, String column) {
        Object value = row.get(column);
        return value == null ? 0.0 : ((Number) value).doubleValue();
    }

    private static String stringValue(Map<String, Object> row, String column) {
        Object value = row.get(column);
        return value == null ? null : String.valueOf(value);
    }

    private static int tableRowCount(Connection connection, String table) throws SQLException {
        return count(connection, "SELECT COUNT(*) FROM " + table);
    }

    private static int tableRowCount(Path databaseFile, String table) throws SQLException {
        try (Connection connection = DriverManager.getConnection(jdbcUrl(databaseFile))) {
            return tableRowCount(connection, table);
        }
    }

    private static Map<String, Integer> tableCounts(Path databaseFile) throws SQLException {
        Map<String, Integer> counts = new LinkedHashMap<>();
        try (Connection connection = DriverManager.getConnection(jdbcUrl(databaseFile))) {
            for (String table : EXPECTED_V7_COUNTS.keySet()) {
                if (tableExists(connection, table)) {
                    counts.put(table, tableRowCount(connection, table));
                }
            }
        }
        return counts;
    }

    private static boolean tableExists(Connection connection, String table) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT name FROM sqlite_master WHERE type = ? AND name = ?")) {
            statement.setString(1, "table");
            statement.setString(2, table);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static boolean indexExists(Connection connection, String index) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT name FROM sqlite_master WHERE type = ? AND name = ?")) {
            statement.setString(1, "index");
            statement.setString(2, index);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static void assertUuidComplete(Connection connection, String table) throws SQLException {
        assertEquals(0, count(connection, "SELECT COUNT(*) FROM " + table
                + " WHERE uuid IS NULL OR trim(uuid) = ?", ""), table + " 不应有空 uuid");
        assertEquals(0, count(connection, "SELECT COUNT(*) FROM " + table
                + " WHERE uuid IS NOT NULL AND length(uuid) <> 36"), table + " uuid 应为 36 位");
        assertEquals(0, count(connection, "SELECT COUNT(*) FROM (SELECT uuid FROM " + table
                + " WHERE uuid IS NOT NULL GROUP BY uuid HAVING COUNT(*) > 1)"),
                table + " uuid 应唯一");
    }

    private static void assertSnapshot(Connection connection, String planName, int expectedExercises)
            throws SQLException {
        String json = text(connection, "SELECT v.snapshot_json FROM plan_version v"
                + " JOIN training_plan p ON p.uuid = v.plan_uuid"
                + " WHERE p.name = ? AND v.version = 1", planName);
        assertNotNull(json, "计划应有 v1 快照：" + planName);
        Map<String, Object> snapshot = SimpleJson.asObject(SimpleJson.parse(json));
        assertEquals(1.0, SimpleJson.number(snapshot, "version", -1), 1e-9, "快照内应写版本号 1");
        assertEquals(planName, SimpleJson.string(snapshot, "name"));
        assertEquals(expectedExercises, SimpleJson.asArray(snapshot.get("exercises")).size());
    }

    private static void assertSquatSnapshotDetails(Connection connection) throws SQLException {
        String json = text(connection, "SELECT v.snapshot_json FROM plan_version v"
                + " JOIN training_plan p ON p.uuid = v.plan_uuid"
                + " WHERE p.name = ? AND v.version = 1", "迁移计划A");
        Map<String, Object> snapshot = SimpleJson.asObject(SimpleJson.parse(json));
        List<Object> exercises = SimpleJson.asArray(snapshot.get("exercises"));
        Map<String, Object> squat = exercises.stream()
                .map(SimpleJson::asObject)
                .filter(exercise -> "深蹲".equals(SimpleJson.string(exercise, "name")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("快照缺少深蹲"));
        assertEquals("LEGS", SimpleJson.string(squat, "muscleGroup"));
        assertEquals("WEIGHTED", SimpleJson.string(squat, "exerciseType"));
        List<Object> sets = SimpleJson.asArray(squat.get("plannedSets"));
        assertEquals(2, sets.size());
        Map<String, Object> firstSet = SimpleJson.asObject(sets.get(0));
        assertEquals(100.5, SimpleJson.number(firstSet, "weight", -1), 1e-9);
        assertEquals(5.0, SimpleJson.number(firstSet, "reps", -1), 1e-9);
        assertEquals(8.0, SimpleJson.number(firstSet, "rpe", -1), 1e-9);
        assertEquals(2.0, SimpleJson.number(firstSet, "rir", -1), 1e-9);
        assertEquals(90.0, SimpleJson.number(firstSet, "restSeconds", -1), 1e-9);
        assertEquals(Boolean.FALSE, firstSet.get("warmup"));
        assertEquals(Boolean.FALSE, firstSet.get("failed"));
        Map<String, Object> secondSet = SimpleJson.asObject(sets.get(1));
        assertEquals(Boolean.TRUE, secondSet.get("failed"));
        assertEquals(1.0, SimpleJson.number(secondSet, "rir", -1), 1e-9);

        Map<String, Object> bench = exercises.stream()
                .map(SimpleJson::asObject)
                .filter(exercise -> "卧推".equals(SimpleJson.string(exercise, "name")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("快照缺少卧推"));
        List<Object> benchSets = SimpleJson.asArray(bench.get("plannedSets"));
        assertEquals(1, benchSets.size());
        Map<String, Object> benchSet = SimpleJson.asObject(benchSets.get(0));
        assertEquals(Boolean.TRUE, benchSet.get("warmup"), "热身组标记应写入快照");
        assertEquals(7.0, SimpleJson.number(benchSet, "rpe", -1), 1e-9);
        assertNull(benchSet.get("rir"), "未记录的 RIR 应保持 JSON null，不伪造为 0");
    }

    private static int userVersion(Path databaseFile) throws SQLException {
        try (Connection connection = DriverManager.getConnection(jdbcUrl(databaseFile));
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA user_version")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private static Path latestMigrationBackup(String prefix) throws Exception {
        Path directory = StoragePaths.migrationBackupDir();
        if (!Files.isDirectory(directory)) {
            return null;
        }
        try (Stream<Path> stream = Files.list(directory)) {
            return stream
                    .filter(path -> path.getFileName().toString().startsWith(prefix))
                    .filter(path -> path.getFileName().toString().endsWith(".db"))
                    .filter(path -> !path.getFileName().toString().contains("rehearsal"))
                    .max(Comparator.comparing(path -> path.getFileName().toString()))
                    .orElse(null);
        }
    }

    private static List<Path> rehearsalFiles() throws Exception {
        Path directory = StoragePaths.migrationBackupDir();
        List<Path> files = new ArrayList<>();
        if (!Files.isDirectory(directory)) {
            return files;
        }
        try (Stream<Path> stream = Files.list(directory)) {
            stream.filter(path -> path.getFileName().toString().contains("rehearsal"))
                    .forEach(files::add);
        }
        return files;
    }

    private static String jdbcUrl(Path databaseFile) {
        return "jdbc:sqlite:" + databaseFile.toAbsolutePath().toString().replace((char) 92, (char) 47);
    }

    private static <T> T withConnection(SqlWork<T> work) throws SQLException {
        try (Connection connection = Database.getConnection()) {
            return work.run(connection);
        }
    }

    @FunctionalInterface
    private interface SqlWork<T> {
        T run(Connection connection) throws SQLException;
    }

    /** 演练成功、真实库失败的迁移：用它验证事务回滚与 FAILED 日志（按库文件名区分演练/真实）。 */
    private static final class FailOnlyOnRealMigration implements Migration {
        @Override
        public int version() {
            return Database.SCHEMA_VERSION + 1;
        }

        @Override
        public String name() {
            return "v12-real-fail";
        }

        @Override
        public void apply(Connection connection) throws SQLException {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE v12_partial (id INTEGER PRIMARY KEY)");
            }
            String databaseFile = null;
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("PRAGMA database_list")) {
                while (rs.next()) {
                    if ("main".equalsIgnoreCase(rs.getString("name"))) {
                        databaseFile = rs.getString("file");
                    }
                }
            }
            if (databaseFile == null || !databaseFile.contains("rehearsal")) {
                throw new SQLException("真实库注入失败（测试）");
            }
        }
    }

    /** 注入的必然失败迁移（version 12，演练阶段即失败，真实库完全不动）。 */
    private static final class FailingMigration implements Migration {
        @Override
        public int version() {
            return Database.SCHEMA_VERSION + 1;
        }

        @Override
        public String name() {
            return "v12-test-failing";
        }

        @Override
        public void apply(Connection connection) throws SQLException {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE v99_probe (id INTEGER PRIMARY KEY)");
            }
            throw new SQLException("注入的迁移失败（测试）");
        }
    }
}
