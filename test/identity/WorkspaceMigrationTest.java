package identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import application.TrainingApplicationService;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceContext;
import application.identity.WorkspaceMigrationService;
import application.identity.WorkspaceRegistry;
import model.BodyMeasurement;
import model.DietEntry;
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
import service.AgentConversationStore;
import service.PhotoVaultKeyStore;
import service.PlannedWorkoutStore;
import storage.AgentMemoryStorage;
import storage.BodyDataStorage;
import storage.Database;
import storage.DietStorage;
import storage.ProposalStorage;
import storage.TrainingSessionStorage;
import util.StoragePaths;

/**
 * 旧 V20 数据 → 本地工作区的安全迁移测试。
 *
 * <p>覆盖：真实 V20 业务库（≥8 类数据）迁移校验（来源哈希、逐表行数、integrity_check、迁移副本）、
 * 幂等重复 prepare、手工回滚、迁移失败保留旧库、WAL 中已提交数据不丢失。</p>
 *
 * <p>测试全部使用 {@link TempDir} 临时根目录，不触碰真实 %APPDATA%。</p>
 */
class WorkspaceMigrationTest {

    private static final LocalDate LEGACY_DATE = LocalDate.of(2026, 11, 1);

    @TempDir
    Path tempDir;

    private Path root;

    @BeforeEach
    void setUp() {
        root = tempDir.resolve("legacy-root");
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, root.toString());
        resetRuntimeState();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        resetRuntimeState();
    }

    private static void resetRuntimeState() {
        WorkspaceContext.clearForTesting();
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        PhotoVaultKeyStore.resetForTesting();
    }

    @Test
    @DisplayName("真实 V20 旧库迁移：创建工作区、VERIFIED、完整性/行数/源哈希一致并保留副本")
    void migrateLegacyV20Database() throws Exception {
        LegacySnapshot snapshot = seedLegacyV20();
        Path sourceDb = root.resolve("fitness_analyzer.db");

        WorkspaceBootstrap.Result result = WorkspaceBootstrap.prepare(root);

        assertTrue(result.migrated(), "检测到旧库时应执行迁移");
        assertFalse(result.firstRun(), "有旧库时不应按首次启动处理");
        assertFalse(result.legacyFallback(), "迁移成功时不应回退旧目录");
        assertNotNull(result.activeWorkspace(), "迁移成功后应返回工作区");
        LocalWorkspace workspace = result.activeWorkspace();
        assertTrue(Files.isDirectory(workspace.directory()));
        assertEquals(LocalWorkspace.STATE_VERIFIED, workspace.state(),
                "迁移全部完成+校验+回滚副本后才标 VERIFIED");
        assertTrue(workspace.active());
        assertTrue(Files.isRegularFile(workspace.databaseFile()), "工作区业务库必须存在");

        WorkspaceRegistry.MigrationRecord record = result.migration();
        assertNotNull(record, "迁移成功应返回迁移记录");
        assertEquals(WorkspaceRegistry.MigrationRecord.STATUS_VERIFIED, record.status());
        assertEquals(root.toAbsolutePath().normalize().toString(), record.sourceDir());
        assertEquals(Integer.valueOf(Database.SCHEMA_VERSION), record.sourceSchema());
        assertEquals(Integer.valueOf(Database.SCHEMA_VERSION), record.targetSchema());
        assertEquals(snapshot.sha256, record.sourceDbSha256(), "迁移记录应固化源库 SHA-256");
        assertEquals(sha256(workspace.databaseFile()), record.targetDbSha256(),
                "迁移记录应固化目标库 SHA-256");
        assertNotNull(record.finishedAt());
        assertNull(record.error());
        assertNotNull(record.detailsJson());
        assertTrue(record.detailsJson().contains("copiedFileCount"));

        assertEquals("ok", integrityCheck(workspace.databaseFile()), "目标库 integrity_check 必须为 ok");
        assertEquals(snapshot.tableCounts, tableCounts(workspace.databaseFile()),
                "目标库逐表行数必须与源库完全一致");

        assertTrue(Files.isRegularFile(sourceDb), "源库不能被删除");
        assertEquals(snapshot.sha256, sha256(sourceDb), "迁移后源库字节哈希必须保持不变");
        assertEquals(snapshot.tableCounts, tableCounts(sourceDb), "源库数据必须原样保留");

        Path migrationBackups = workspace.directory().resolve("backup").resolve("migrations");
        assertTrue(Files.isDirectory(migrationBackups), "应存在 backup/migrations 目录");
        Path backupCopy;
        try (Stream<Path> stream = Files.list(migrationBackups)) {
            backupCopy = stream.filter(path -> path.getFileName().toString().startsWith("legacy-source-"))
                    .filter(path -> path.getFileName().toString().endsWith(".db"))
                    .findFirst().orElse(null);
        }
        assertNotNull(backupCopy, "backup/migrations 下应有源库副本");
        assertEquals("ok", integrityCheck(backupCopy), "迁移副本必须是可打开的完整 SQLite 快照");
        assertEquals(snapshot.tableCounts, tableCounts(backupCopy),
                "迁移副本必须与源库逐表行数一致（VACUUM INTO 逻辑副本）");

        assertTrue(Files.isRegularFile(workspace.directory().resolve("photos").resolve("vault")
                .resolve("legacy-photo.fapv")), "照片目录应复制到工作区");
        assertTrue(Files.isRegularFile(workspace.directory().resolve("app_prefs.properties")),
                "偏好文件应复制到工作区");
        assertTrue(Files.isRegularFile(workspace.directory().resolve("training_plans.dat")),
                "训练计划文件应复制到工作区");
        assertTrue(Files.isDirectory(workspace.directory().resolve("ai_chat_agent")),
                "Agent 对话目录应复制到工作区");

        assertEquals(workspace.id(), result.registry().activeWorkspace().orElseThrow().id(),
                "迁移成功后 active workspace 应持久化指向该工作区");

        WorkspaceBootstrap.activate(result.registry(), workspace, null, WorkspaceContext.MODE_LOCAL_ACCOUNT);
        Database.resetForTesting();
        Database.initialize();
        assertEquals(workspace.id(), WorkspaceContext.current().workspaceId());
        assertEquals(workspace.databaseFile().toAbsolutePath().normalize(),
                StoragePaths.dbPath().toAbsolutePath().normalize());

        TrainingSession session = new TrainingSessionStorage()
                .loadSessionByClientId("旧计划", "legacy-session");
        assertNotNull(session, "训练会话应迁移成功");
        assertEquals("legacy-session-uuid", session.getUuid());
        assertEquals("legacy-source-workout", session.getSourceWorkoutUuid());
        assertEquals(1, session.getRecords().size());
        assertEquals("深蹲", session.getRecords().get(0).getExercise().getName());
        assertEquals(2, session.getRecords().get(0).getSets().size());

        List<DietEntry> dietEntries = new DietStorage().entriesOn(LEGACY_DATE);
        assertEquals(1, dietEntries.size());
        assertEquals("鸡蛋", dietEntries.get(0).name());

        BodyMeasurement body = new BodyDataStorage().getLatestBodyData();
        assertNotNull(body);
        assertEquals(72.5, body.getWeight(), 0.001);

        AgentMemoryStorage.StoredMemory memory = new AgentMemoryStorage()
                .find("mem-legacy").orElseThrow();
        assertEquals("家庭哑铃", memory.value());

        List<PlannedWorkoutStore.PlannedWorkout> planned = PlannedWorkoutStore.load("旧计划");
        assertEquals(1, planned.size());
        assertEquals("卧推", planned.get(0).exercises().get(0).name());

        assertNotNull(new TrainingApplicationService().loadDraft("legacy-draft"));
        assertEquals("ADD_SET", new ProposalStorage().find("prop-legacy").orElseThrow().kind());
        assertEquals(1, AgentConversationStore.list("旧计划").size(), "Agent 对话文件应已复制");
    }

    @Test
    @DisplayName("重复 prepare 幂等：不新增工作区/迁移记录，返回既有工作区")
    void prepareIsIdempotent() throws Exception {
        seedLegacyV20();
        WorkspaceBootstrap.Result first = WorkspaceBootstrap.prepare(root);
        assertTrue(first.migrated());
        int workspaceCount = first.registry().listWorkspaces().size();
        int migrationCount = first.registry().listMigrations().size();

        WorkspaceBootstrap.Result second = WorkspaceBootstrap.prepare(root);

        assertFalse(second.migrated(), "第二次 prepare 不应再执行迁移");
        assertFalse(second.legacyFallback());
        assertEquals(first.activeWorkspace().id(), second.activeWorkspace().id(),
                "第二次 prepare 应返回既有工作区");
        assertEquals(workspaceCount, second.registry().listWorkspaces().size(),
                "幂等 prepare 不能新增工作区");
        assertEquals(migrationCount, second.registry().listMigrations().size(),
                "幂等 prepare 不能新增迁移记录");
        assertEquals(first.activeWorkspace().id(),
                WorkspaceMigrationService.findVerifiedWorkspace(second.registry(), root).id());
    }

    @Test
    @DisplayName("手工回滚：目标归档到 workspaces/.failed、记录 ROLLED_BACK、源数据仍在")
    void rollbackArchivesTargetAndKeepsSource() throws Exception {
        LegacySnapshot snapshot = seedLegacyV20();
        Path sourceDb = root.resolve("fitness_analyzer.db");
        WorkspaceBootstrap.Result result = WorkspaceBootstrap.prepare(root);
        LocalWorkspace workspace = result.activeWorkspace();
        Path targetDirectory = workspace.directory();
        String migrationId = result.migration().id();

        assertTrue(new WorkspaceMigrationService().rollback(result.registry(), migrationId));

        WorkspaceRegistry.MigrationRecord record = result.registry()
                .findMigration(migrationId).orElseThrow();
        assertEquals(WorkspaceRegistry.MigrationRecord.STATUS_ROLLED_BACK, record.status());
        assertNotNull(record.detailsJson());
        assertTrue(record.detailsJson().contains("archivedTo"));

        LocalWorkspace archived = result.registry().findWorkspace(workspace.id()).orElseThrow();
        assertFalse(archived.active(), "回滚后工作区应归档");
        assertFalse(Files.exists(targetDirectory), "回滚后原工作区目录应被移走");

        Path failedRoot = root.resolve("workspaces").resolve(".failed");
        assertTrue(Files.isDirectory(failedRoot), "应创建 workspaces/.failed 归档目录");
        Path archivedDirectory;
        try (Stream<Path> stream = Files.list(failedRoot)) {
            archivedDirectory = stream.filter(path -> path.getFileName().toString()
                    .startsWith(workspace.id() + "-")).findFirst().orElse(null);
        }
        assertNotNull(archivedDirectory, "归档目录应以被回滚工作区 id 命名");
        assertTrue(Files.isRegularFile(archivedDirectory.resolve("fitness_analyzer.db")),
                "归档目录应保留迁移后的业务库");

        assertTrue(Files.isRegularFile(sourceDb), "回滚不能删除源库");
        assertEquals(snapshot.sha256, sha256(sourceDb));
        assertEquals(snapshot.tableCounts, tableCounts(sourceDb));
        assertTrue(result.registry().activeWorkspace().isEmpty(),
                "回滚后 active workspace 不应再指向已归档工作区");
    }

    @Test
    @DisplayName("迁移失败：记录 FAILED、prepare 回退 legacy、源库仍完整可打开")
    void migrationFailureFallsBackToLegacy() throws Exception {
        LegacySnapshot snapshot = seedLegacyV20();
        Path sourceDb = root.resolve("fitness_analyzer.db");

        // 迁移 staging 显式使用当前 java.io.tmpdir（见 WorkspaceMigrationService）；
        // 把属性指向一个普通文件即可稳定注入“无法创建暂存目录/目标不可写”的失败，
        // 覆盖与“工作区库不可写/目标冲突”相同的 catch 分支，且不触碰 ACL 或真实临时目录。
        Path unusableTemp = tempDir.resolve("unusable-tmp");
        Files.writeString(unusableTemp, "not a directory");
        String originalTempDir = System.getProperty("java.io.tmpdir");
        System.setProperty("java.io.tmpdir", unusableTemp.toString());
        WorkspaceBootstrap.Result result;
        try {
            result = WorkspaceBootstrap.prepare(root);
        } finally {
            System.setProperty("java.io.tmpdir", originalTempDir);
        }

        assertTrue(result.legacyFallback(), "迁移失败必须回退到旧目录模式");
        assertFalse(result.migrated());
        assertNull(result.activeWorkspace(), "失败时不应返回可用工作区");
        assertNotNull(result.migration(), "失败也应保留迁移记录用于排障/重试");
        assertEquals(WorkspaceRegistry.MigrationRecord.STATUS_FAILED,
                result.migration().status());
        assertNotNull(result.migration().error());
        assertFalse(result.migration().error().isBlank());
        assertTrue(result.message().contains("保留原始数据"),
                "失败消息应明确说明原数据已保留：" + result.message());
        assertTrue(result.registry().listActiveWorkspaces().isEmpty(),
                "失败工作区不得进入可选列表（state 必须是非 VERIFIED）");
        LocalWorkspace failedWorkspace = result.registry()
                .findWorkspace(result.migration().targetWorkspaceId()).orElseThrow();
        assertEquals(LocalWorkspace.STATE_FAILED, failedWorkspace.state(),
                "3.4-B A：失败目标标 FAILED（不再归档），目录保留排障但绝不激活");

        assertTrue(Files.isRegularFile(sourceDb), "失败的迁移不能删除源库");
        assertEquals("ok", integrityCheck(sourceDb), "失败后源库应仍可打开且完整");
        assertEquals(snapshot.tableCounts, tableCounts(sourceDb), "源库数据必须原样保留");
        assertEquals(snapshot.sha256, sha256(sourceDb), "迁移失败不能改写源库字节");

        // 失败后下一次启动必须重试迁移（旧库仍保留，不能静默挑中失败留下的空工作区）
        WorkspaceBootstrap.Result retry = WorkspaceBootstrap.prepare(root);
        assertTrue(retry.migrated(), "失败后下一次 prepare 应重试迁移");
        assertNotNull(retry.activeWorkspace());
        assertEquals(WorkspaceRegistry.MigrationRecord.STATUS_VERIFIED, retry.migration().status());
        assertEquals(2, retry.registry().listMigrations().size(),
                "一次失败 + 一次成功应各留一条迁移记录");
        assertEquals(1, retry.registry().listActiveWorkspaces().size());
        assertEquals(snapshot.sha256, sha256(sourceDb), "重试迁移同样不能改写源库字节");
        assertTrue(Files.isRegularFile(retry.activeWorkspace().databaseFile()));
    }

    @Test
    @DisplayName("旧库带 -wal：VACUUM INTO 复制已提交但未 checkpoint 的数据")
    void migrationKeepsCommittedWalData() throws Exception {
        seedLegacyV20();
        Path sourceDb = root.resolve("fitness_analyzer.db");
        Path walFile = root.resolve("fitness_analyzer.db-wal");

        try (Connection keepAlive = Database.getConnection()) {
            // 用同一个保持打开的连接提交数据：最后一个连接未关闭时 SQLite 不会把 WAL 并回主库。
            try (Statement insert = keepAlive.createStatement()) {
                insert.executeUpdate("INSERT INTO diet_entry(entry_date, meal, name, calories,"
                        + " protein, carbs, fat, uuid, profile_id) VALUES('2026-11-01', '加餐',"
                        + " 'WAL 蛋白粉', 120, 24, 2, 1, 'wal-diet-uuid', '"
                        + Database.DEFAULT_PROFILE_ID + "')");
            }
            assertTrue(Files.exists(walFile), "保持连接时 -wal 文件应存在");
            assertTrue(Files.size(walFile) > 0L, "已提交数据应仍在 WAL 中");

            WorkspaceBootstrap.Result result = WorkspaceBootstrap.prepare(root);
            assertTrue(result.migrated());
            assertNotNull(result.activeWorkspace());
            assertEquals("ok", integrityCheck(result.activeWorkspace().databaseFile()));

            try (Connection target = DriverManager.getConnection(
                         sqliteUrl(result.activeWorkspace().databaseFile()));
                 Statement statement = target.createStatement();
                 ResultSet rs = statement.executeQuery(
                         "SELECT COUNT(*) FROM diet_entry WHERE name = 'WAL 蛋白粉'")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1),
                        "VACUUM INTO 必须包含迁移时仍在 WAL 中的已提交数据");
            }
        }
    }

    @Test
    @DisplayName("全新目录：prepare 返回首次启动，不创建业务工作区")
    void freshRootIsFirstRun() {
        WorkspaceBootstrap.Result result = WorkspaceBootstrap.prepare(root);
        assertTrue(result.firstRun());
        assertFalse(result.migrated());
        assertFalse(result.legacyFallback());
        assertNull(result.activeWorkspace());
        assertTrue(result.registry().listWorkspaces().isEmpty());
        assertTrue(result.registry().listMigrations().isEmpty());
        assertTrue(Files.isRegularFile(root.resolve("identity.db")));
        assertTrue(Files.isDirectory(root.resolve("workspaces")));
    }

    // ------------------------------------------------------------------ 测试夹具

    private record LegacySnapshot(String sha256, Map<String, Integer> tableCounts) {
    }

    /** 构造真实 V20 旧业务库：训练计划/会话/记录/组、饮食、身体、Agent 记忆、日程、草稿、提案等。 */
    private LegacySnapshot seedLegacyV20() throws Exception {
        Files.createDirectories(root);
        resetRuntimeState();
        Database.initialize();
        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion(), "夹具必须是当前 V20 业务库");

        TrainingPlan plan = new TrainingPlan("旧计划");
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        plan.addExercise(squat);

        TrainingSession session = new TrainingSession(LEGACY_DATE);
        session.setClientId("legacy-session");
        session.setUuid("legacy-session-uuid");
        session.setSourceWorkoutUuid("legacy-source-workout");
        session.setStatus(TrainingSession.STATUS_COMPLETED);
        session.setRevision(3);
        session.setLocalStartedAt("2026-11-01T18:00:00+08:00");
        session.setEndedAt("2026-11-01T19:00:00+08:00");
        session.setZoneId("Asia/Shanghai");

        TrainingSet firstSet = new TrainingSet(100.0, 5);
        firstSet.setClientId("legacy-set-1");
        firstSet.setUuid("legacy-set-uuid-1");
        firstSet.setCompletedAt("2026-11-01T18:10:00+08:00");
        TrainingSet secondSet = new TrainingSet(105.0, 5);
        secondSet.setClientId("legacy-set-2");
        secondSet.setUuid("legacy-set-uuid-2");
        TrainingRecord record = new TrainingRecord(squat, List.of(firstSet, secondSet), 8, 0);
        record.setUuid("legacy-record-uuid");
        session.addRecord(record);
        plan.addSession(session);
        new TrainingApplicationService().finishSession(plan, session, null);

        new DietStorage().addEntry(DietEntry.newEntry(LEGACY_DATE, "早餐", "鸡蛋",
                300, 20, 2, 15, DietEntry.BASIS_TOTAL, null, DietEntry.COMPLETE,
                DietEntry.PROVENANCE_MANUAL));

        BodyMeasurement body = new BodyMeasurement(LEGACY_DATE);
        body.setWeight(72.5);
        body.setBodyFatPercentage(18.0);
        body.setWaistCircumference(80.0);
        assertTrue(new BodyDataStorage().saveBodyData(body) > 0);

        String now = "2026-11-01T12:00:00Z";
        new AgentMemoryStorage().insert(new AgentMemoryStorage.StoredMemory(
                "mem-legacy", Database.DEFAULT_PROFILE_ID, "preference", "equipment",
                "家庭哑铃", "USER_CONFIRMED", "HIGH", now, now, null, 1L));

        PlannedWorkoutStore.save("旧计划", List.of(new PlannedWorkoutStore.PlannedWorkout(
                LEGACY_DATE, "胸", List.of(new PlannedWorkoutStore.PlannedExercise(
                        "卧推", 3, 8, 7.5, 60.0)))));

        new TrainingApplicationService().saveDraft("legacy-draft", "旧计划", "{\"step\":1}");

        new ProposalStorage().save(new ProposalStorage.StoredProposal("prop-legacy",
                Database.DEFAULT_PROFILE_ID, "ADD_SET", "{\"weight\":100}", "payload-hash",
                null, ProposalStorage.STATE_DRAFT, now, null, null, null, null));

        AgentConversationStore.save("旧计划", "legacy-conversation", "旧对话",
                List.of(new AgentConversationStore.Message("user", "迁移前的一条消息")));

        Path photos = root.resolve("photos").resolve("vault");
        Files.createDirectories(photos);
        Files.write(photos.resolve("legacy-photo.fapv"), new byte[] { 1, 2, 3, 4 });
        Files.writeString(root.resolve("training_plans.dat"), "legacy plans", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("app_prefs.properties"), "theme=dark" + System.lineSeparator(),
                StandardCharsets.UTF_8);

        Database.resetForTesting();
        assertFalse(Files.exists(root.resolve("fitness_analyzer.db-wal")),
                "夹具前置条件：无遗留 WAL，才能断言源库哈希在迁移后不变");

        Path sourceDb = root.resolve("fitness_analyzer.db");
        Map<String, Integer> counts = new LinkedHashMap<>(tableCounts(sourceDb));
        assertTrue(counts.size() >= 6, "夹具应包含至少 6 类业务数据表，实际：" + counts);
        assertTrue(counts.getOrDefault("training_plan", 0) >= 1);
        assertTrue(counts.getOrDefault("training_session", 0) >= 1);
        assertTrue(counts.getOrDefault("diet_entry", 0) >= 1);
        assertTrue(counts.getOrDefault("body_data", 0) >= 1);
        assertTrue(counts.getOrDefault("agent_memory", 0) >= 1);
        assertTrue(counts.getOrDefault("planned_workout", 0) >= 1);
        assertTrue(counts.getOrDefault("workout_session_draft", 0) >= 1);
        assertTrue(counts.getOrDefault("action_proposal", 0) >= 1);
        return new LegacySnapshot(sha256(sourceDb), counts);
    }

    private static String sqliteUrl(Path file) {
        return "jdbc:sqlite:" + file.toAbsolutePath().normalize().toString().replace('\\', '/');
    }

    private static String sha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (java.io.InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[65536];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if (read > 0) {
                    digest.update(buffer, 0, read);
                }
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String integrityCheck(Path databaseFile) throws Exception {
        try (Connection connection = DriverManager.getConnection(sqliteUrl(databaseFile));
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA integrity_check")) {
            return rs.next() ? rs.getString(1) : "unknown";
        }
    }

    private static Map<String, Integer> tableCounts(Path databaseFile) throws Exception {
        Map<String, Integer> counts = new LinkedHashMap<>();
        List<String> tables = new ArrayList<>();
        try (Connection connection = DriverManager.getConnection(sqliteUrl(databaseFile));
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(
                     "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' "
                             + "ORDER BY name")) {
            while (rs.next()) {
                tables.add(rs.getString(1));
            }
        }
        try (Connection connection = DriverManager.getConnection(sqliteUrl(databaseFile));
             Statement statement = connection.createStatement()) {
            for (String table : tables) {
                try (ResultSet rs = statement.executeQuery(
                        "SELECT COUNT(*) FROM \"" + table.replace("\"", "\"\"") + "\"")) {
                    if (rs.next()) {
                        counts.put(table, rs.getInt(1));
                    }
                }
            }
        }
        return counts;
    }
}