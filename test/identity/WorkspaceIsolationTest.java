package identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import api.ApiDeviceTokenStore;
import application.TrainingApplicationService;
import application.adaptive.GoalState;
import application.identity.AccountIdentity;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceContext;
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
import service.BackupService;
import service.PhotoVault;
import service.PhotoVaultKeyStore;
import storage.AdaptiveDecisionStorage;
import storage.AgentMemoryStorage;
import storage.BodyDataStorage;
import storage.Database;
import storage.DietStorage;
import storage.ProposalStorage;
import storage.TrainingSessionStorage;
import storage.identity.IdentityDatabase;
import util.StoragePaths;

/**
 * 双工作区全业务隔离测试：同一数据根目录下两个工作区各自持有训练/饮食/身体/Agent 记忆/
 * 对话/草稿/备份/照片/提案/移动端令牌，切换后互不可见、互不覆盖。
 *
 * <p>隔离的物理边界是工作区目录：业务库、photos/vault、vault/photo.key、backup、ai_chat_agent、
 * api/devices.json 全部位于各自工作区目录内，不依赖业务表里的 profile_id 过滤。</p>
 */
class WorkspaceIsolationTest {

    private static final LocalDate DATA_DATE = LocalDate.of(2026, 11, 6);
    private static final String PLAN_NAME = "Shared Plan";

    @TempDir
    Path tempDir;

    private Path root;
    private WorkspaceRegistry registry;
    private LocalWorkspace workspaceA;
    private LocalWorkspace workspaceB;
    private final Map<String, String> tokens = new HashMap<>();
    private final Map<String, Path> photos = new HashMap<>();

    @BeforeEach
    void setUp() {
        root = tempDir.resolve("root");
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, root.toString());
        resetRuntimeState();
        IdentityDatabase identityDatabase = new IdentityDatabase(root.resolve("identity.db"));
        identityDatabase.initialize();
        registry = new WorkspaceRegistry(identityDatabase, root);
        AccountIdentity account = registry.createLocalAccount("隔离测试用户");
        workspaceA = WorkspaceBootstrap.createDefaultWorkspace(registry, account, "工作区 A");
        workspaceB = WorkspaceBootstrap.createDefaultWorkspace(registry, account, "工作区 B");
        seedWorkspace(workspaceA, "A", "深蹲", MuscleGroup.LEGS, 100.0, 70.5, "ADD_SET");
        seedWorkspace(workspaceB, "B", "卧推", MuscleGroup.CHEST, 60.0, 80.5, "REMOVE_SET");
        useWorkspace(workspaceA);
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

    /** 激活工作区并让业务库连接指向它（生产上等价于一次安全重启后的启动）。 */
    private void useWorkspace(LocalWorkspace workspace) {
        WorkspaceBootstrap.activate(registry, workspace, null, WorkspaceContext.MODE_LOCAL);
        Database.resetForTesting();
        Database.initialize();
        // 模拟启动编排 recordSchema：业务库建表/迁移完成后回写版本并保持 VERIFIED。
        registry.updateBusinessSchemaVersion(workspace.id(), Database.getSchemaVersion());
        registry.markWorkspaceVerified(workspace.id(), Database.getSchemaVersion());
        assertEquals(workspace.id(), WorkspaceContext.current().workspaceId());
        assertEquals(workspace.databaseFile().toAbsolutePath().normalize(),
                StoragePaths.dbPath().toAbsolutePath().normalize());
    }

    /** 往一个工作区写入全部业务类别；同名计划但动作/组/训练量按 tag 不同。 */
    private void seedWorkspace(LocalWorkspace workspace, String tag, String exerciseName,
                               MuscleGroup muscleGroup, double weight, double bodyWeight,
                               String proposalKind) {
        try {
            useWorkspace(workspace);

            TrainingPlan plan = new TrainingPlan(PLAN_NAME);
            Exercise exercise = new Exercise(exerciseName, muscleGroup, ExerciseType.WEIGHTED);
            plan.addExercise(exercise);

            TrainingSession session = new TrainingSession(DATA_DATE);
            session.setClientId("session-" + tag);
            session.setUuid("session-uuid-" + tag);
            session.setSourceWorkoutUuid("source-workout-" + tag);
            session.setSourcePrescriptionRevision(2);
            session.setStatus(TrainingSession.STATUS_COMPLETED);
            session.setRevision(2);
            session.setLocalStartedAt("2026-11-06T18:00:00+08:00");
            session.setEndedAt("2026-11-06T19:00:00+08:00");
            session.setZoneId("Asia/Shanghai");

            TrainingSet firstSet = new TrainingSet(weight, 5);
            firstSet.setClientId("set1-" + tag);
            firstSet.setUuid("set-uuid1-" + tag);
            firstSet.setState(TrainingSet.STATE_COMPLETED);
            firstSet.setCompletedAt("2026-11-06T18:10:00+08:00");
            firstSet.setRpe(8.0);
            List<TrainingSet> sets;
            if ("A".equals(tag)) {
                TrainingSet secondSet = new TrainingSet(weight + 5.0, 5);
                secondSet.setClientId("set2-" + tag);
                secondSet.setUuid("set-uuid2-" + tag);
                secondSet.setState(TrainingSet.STATE_COMPLETED);
                sets = List.of(firstSet, secondSet);
            } else {
                sets = List.of(firstSet);
            }

            TrainingRecord record = new TrainingRecord(exercise, sets, 8, 0);
            record.setUuid("record-uuid-" + tag);
            session.addRecord(record);
            plan.addSession(session);
            new TrainingApplicationService().finishSession(plan, session, null);

            new DietStorage().addEntry(DietEntry.newEntry(DATA_DATE, "早餐", "早餐-" + tag,
                    500, 30, 40, 15, DietEntry.BASIS_TOTAL, null, DietEntry.COMPLETE,
                    DietEntry.PROVENANCE_MANUAL));

            BodyMeasurement body = new BodyMeasurement(DATA_DATE);
            body.setWeight(bodyWeight);
            body.setBodyFatPercentage("A".equals(tag) ? 18.0 : 20.0);
            assertTrue(new BodyDataStorage().saveBodyData(body) > 0);

            String now = "2026-11-06T12:00:00Z";
            new AgentMemoryStorage().insert(new AgentMemoryStorage.StoredMemory(
                    "mem-" + tag, Database.DEFAULT_PROFILE_ID, "preference", "equipment",
                    "记忆-" + tag, "USER_CONFIRMED", "HIGH", now, now, null, 1L));

            // 不同工作区的健身目标也必须是独立数据。
            new AdaptiveDecisionStorage().saveGoal(new GoalState("goal-" + tag,
                    Database.DEFAULT_PROFILE_ID, "STRENGTH", "strength_e1rm_kg",
                    "A".equals(tag) ? GoalState.DIRECTION_UP : GoalState.DIRECTION_MAINTAIN,
                    "深蹲", "A".equals(tag) ? 120.0 : 70.0, 8, "{}", 1, "HIGH",
                    "ACTIVE", 1, now, now));

            AgentConversationStore.save(PLAN_NAME, "conv-" + tag, "对话-" + tag,
                    List.of(new AgentConversationStore.Message("user", "消息-" + tag)));

            new TrainingApplicationService().saveDraft("draft-" + tag, PLAN_NAME,
                    "{\"tag\":\"" + tag + "\"}");

            new ProposalStorage().save(new ProposalStorage.StoredProposal("prop-" + tag,
                    Database.DEFAULT_PROFILE_ID, proposalKind, "{}", "hash-" + tag,
                    null, ProposalStorage.STATE_DRAFT, now, null, null, null, null));

            Path photo = PhotoVault.newPhotoPath("photo-" + tag);
            PhotoVault.encryptBytes(("photo-" + tag).getBytes(StandardCharsets.UTF_8), photo);
            photos.put(tag, photo);

            Files.createDirectories(workspace.directory().resolve("backups"));
            Path backupZip = workspace.directory().resolve("backups").resolve("manual-" + tag + ".zip");
            BackupService.createBackup(backupZip.toFile());

            ApiDeviceTokenStore tokenStore = new ApiDeviceTokenStore(workspace.directory(),
                    workspace.id(), workspace.displayName());
            tokens.put(tag, tokenStore.issue("手机-" + tag, Duration.ofDays(30)).token());
        } catch (Exception e) {
            throw new IllegalStateException("构造工作区 " + tag + " 数据失败", e);
        }
    }

    @Test
    @DisplayName("训练计划/会话/记录/组：同名计划在两个工作区各自独立")
    void trainingDataIsolated() {
        TrainingSessionStorage storage = new TrainingSessionStorage();

        TrainingSession sessionA = storage.loadSessionByClientId(PLAN_NAME, "session-A");
        assertNotNull(sessionA, "工作区 A 应能读到自己的会话");
        assertEquals("session-uuid-A", sessionA.getUuid());
        assertEquals("source-workout-A", sessionA.getSourceWorkoutUuid());
        assertEquals(2, sessionA.getRevision());
        assertEquals(1, sessionA.getRecords().size());
        TrainingRecord recordA = sessionA.getRecords().get(0);
        assertEquals("record-uuid-A", recordA.getUuid());
        assertEquals("深蹲", recordA.getExercise().getName());
        assertEquals(2, recordA.getSets().size(), "A 有 2 组");
        assertEquals("set-uuid1-A", recordA.getSets().get(0).getUuid());
        assertEquals("set1-A", recordA.getSets().get(0).getClientId());
        assertEquals(100.0, recordA.getSets().get(0).getWeight(), 0.001);
        assertEquals(105.0, recordA.getSets().get(1).getWeight(), 0.001);
        assertNull(storage.loadSessionByClientId(PLAN_NAME, "session-B"),
                "B 的会话不得出现在 A 库");
        assertEquals(-1, storage.findSessionIdByClientId(PLAN_NAME, "session-B"));

        useWorkspace(workspaceB);
        TrainingSession sessionB = storage.loadSessionByClientId(PLAN_NAME, "session-B");
        assertNotNull(sessionB);
        assertEquals("session-uuid-B", sessionB.getUuid());
        assertEquals("source-workout-B", sessionB.getSourceWorkoutUuid());
        TrainingRecord recordB = sessionB.getRecords().get(0);
        assertEquals("record-uuid-B", recordB.getUuid());
        assertEquals("卧推", recordB.getExercise().getName());
        assertEquals(1, recordB.getSets().size(), "B 只有 1 组，不能被 A 的 2 组覆盖");
        assertEquals(60.0, recordB.getSets().get(0).getWeight(), 0.001);
        assertEquals("set-uuid1-B", recordB.getSets().get(0).getUuid());
        assertNull(storage.loadSessionByClientId(PLAN_NAME, "session-A"));

        useWorkspace(workspaceA);
        TrainingSession sessionAAgain = storage.loadSessionByClientId(PLAN_NAME, "session-A");
        assertNotNull(sessionAAgain);
        assertEquals(2, sessionAAgain.getRecords().get(0).getSets().size());
        assertEquals("深蹲", sessionAAgain.getRecords().get(0).getExercise().getName());
        assertNull(storage.loadSessionByClientId(PLAN_NAME, "session-B"));
    }

    @Test
    @DisplayName("饮食/身体数据/Agent 记忆/Agent 对话/训练草稿按工作区隔离")
    void lifestyleAndAgentDataIsolated() {
        List<DietEntry> dietA = new DietStorage().entriesOn(DATA_DATE);
        assertEquals(1, dietA.size());
        assertEquals("早餐-A", dietA.get(0).name());

        BodyMeasurement bodyA = new BodyDataStorage().getLatestBodyData();
        assertNotNull(bodyA);
        assertEquals(70.5, bodyA.getWeight(), 0.001);
        assertEquals(1, new BodyDataStorage().loadAllBodyData().size());

        List<AgentMemoryStorage.StoredMemory> memoriesA = new AgentMemoryStorage()
                .list(Database.DEFAULT_PROFILE_ID, null, false, 50);
        assertEquals(1, memoriesA.size());
        assertEquals("记忆-A", memoriesA.get(0).value());
        assertTrue(new AgentMemoryStorage().find("mem-B").isEmpty());

        List<AgentConversationStore.Conversation> conversationsA =
                AgentConversationStore.list(PLAN_NAME);
        assertEquals(1, conversationsA.size());
        assertEquals("对话-A", conversationsA.get(0).title());
        assertEquals("消息-A", conversationsA.get(0).messages().get(0).content());
        assertTrue(Files.isDirectory(workspaceA.directory().resolve("ai_chat_agent")));

        TrainingApplicationService application = new TrainingApplicationService();
        TrainingApplicationService.SessionDraft draftA = application.loadDraft("draft-A");
        assertNotNull(draftA);
        assertTrue(draftA.payloadJson().contains("A"));
        assertNull(application.loadDraft("draft-B"), "B 的草稿不得出现在 A 库");

        useWorkspace(workspaceB);
        assertEquals("早餐-B", new DietStorage().entriesOn(DATA_DATE).get(0).name());
        assertEquals(80.5, new BodyDataStorage().getLatestBodyData().getWeight(), 0.001);
        assertEquals("记忆-B", new AgentMemoryStorage()
                .list(Database.DEFAULT_PROFILE_ID, null, false, 50).get(0).value());
        assertEquals("对话-B", AgentConversationStore.list(PLAN_NAME).get(0).title());
        assertTrue(application.loadDraft("draft-B").payloadJson().contains("B"));
        assertNull(application.loadDraft("draft-A"));

        useWorkspace(workspaceA);
        assertEquals("早餐-A", new DietStorage().entriesOn(DATA_DATE).get(0).name());
        assertEquals("记忆-A", new AgentMemoryStorage()
                .list(Database.DEFAULT_PROFILE_ID, null, false, 50).get(0).value());
    }

    @Test
    @DisplayName("健身目标：两个工作区各自保存不同方向/数值的目标，互不可见")
    void goalsIsolated() {
        AdaptiveDecisionStorage decisions = new AdaptiveDecisionStorage();
        GoalState goalA = decisions.activeGoal(Database.DEFAULT_PROFILE_ID).orElseThrow();
        assertEquals("goal-A", goalA.id());
        assertEquals(GoalState.DIRECTION_UP, goalA.targetDirection());
        assertEquals(120.0, goalA.targetValue(), 1e-9);
        assertTrue(decisions.goal("goal-B").isEmpty(), "B 的目标不得出现在 A 库");
        assertEquals(1, decisions.goals(Database.DEFAULT_PROFILE_ID, 10).size());

        useWorkspace(workspaceB);
        GoalState goalB = decisions.activeGoal(Database.DEFAULT_PROFILE_ID).orElseThrow();
        assertEquals("goal-B", goalB.id());
        assertEquals(GoalState.DIRECTION_MAINTAIN, goalB.targetDirection());
        assertEquals(70.0, goalB.targetValue(), 1e-9);
        assertTrue(decisions.goal("goal-A").isEmpty(), "A 的目标不得出现在 B 库");
        assertEquals(1, decisions.goals(Database.DEFAULT_PROFILE_ID, 10).size());

        useWorkspace(workspaceA);
        assertEquals("goal-A", decisions.activeGoal(Database.DEFAULT_PROFILE_ID).orElseThrow().id());
    }

    @Test
    @DisplayName("备份/照片与密钥/提案/LAN 设备令牌落在各自工作区且互不可用")
    void artifactsAndTokensIsolated() throws Exception {
        Path zipA = workspaceA.directory().resolve("backups").resolve("manual-A.zip");
        assertTrue(Files.isRegularFile(zipA), "A 的备份 zip 应存在");
        assertFalse(Files.exists(workspaceA.directory().resolve("backups").resolve("manual-B.zip")),
                "B 的备份不能写进 A 的备份目录");
        try (ZipFile zip = new ZipFile(zipA.toFile())) {
            assertNotNull(zip.getEntry("fitness_analyzer.db"), "备份应包含业务库");
            assertNotNull(zip.getEntry("photos/vault/photo-A.fapv"), "备份应包含 A 的加密照片");
            assertTrue(zip.stream().map(ZipEntry::getName).anyMatch(name -> name.startsWith("ai_chat_agent/")),
                    "备份应包含 A 的 Agent 对话目录");
        }

        Path vaultDirA = workspaceA.directory().resolve("photos").resolve("vault");
        assertTrue(PhotoVault.vaultDir().toAbsolutePath().normalize()
                .startsWith(workspaceA.directory().toAbsolutePath().normalize()),
                "照片库目录必须位于当前工作区");
        assertEquals(vaultDirA.toAbsolutePath().normalize(),
                PhotoVault.vaultDir().toAbsolutePath().normalize());
        Path keyFileA = workspaceA.directory().resolve("vault").resolve("photo.key");
        assertEquals(keyFileA.toAbsolutePath().normalize(),
                PhotoVaultKeyStore.keyPath().toAbsolutePath().normalize());
        assertTrue(Files.isRegularFile(keyFileA), "A 的照片密钥应落在 A/vault/photo.key");
        assertTrue(PhotoVault.verify(photos.get("A")));
        assertEquals("photo-A", new String(PhotoVault.decryptToBytes(photos.get("A")),
                StandardCharsets.UTF_8));
        assertFalse(PhotoVault.verify(photos.get("B")),
                "A 工作区的密钥不能解开 B 工作区的照片");

        ProposalStorage proposalStorage = new ProposalStorage();
        ProposalStorage.StoredProposal proposalA = proposalStorage.find("prop-A").orElseThrow();
        assertEquals("ADD_SET", proposalA.kind());
        assertEquals(ProposalStorage.STATE_DRAFT, proposalA.state());
        assertTrue(proposalStorage.find("prop-B").isEmpty(), "B 的提案不得出现在 A 库");

        ApiDeviceTokenStore tokenStoreA = new ApiDeviceTokenStore(workspaceA.directory(),
                workspaceA.id(), workspaceA.displayName());
        assertEquals(workspaceA.directory().resolve("api").resolve("devices.json")
                .toAbsolutePath().normalize(), tokenStoreA.file().toAbsolutePath().normalize());
        assertTrue(tokenStoreA.validate(tokens.get("A")).isPresent(), "A 令牌在 A 工作区有效");
        assertEquals(workspaceA.id(), tokenStoreA.validate(tokens.get("A")).orElseThrow().workspaceId());
        assertTrue(tokenStoreA.validate(tokens.get("B")).isEmpty(),
                "B 的令牌文件不在 A 工作区，校验必须失败");
        ApiDeviceTokenStore crossWorkspace = new ApiDeviceTokenStore(workspaceB.directory(),
                workspaceA.id(), workspaceA.displayName());
        assertTrue(crossWorkspace.validate(tokens.get("B")).isEmpty(),
                "绑定 A 的 store 不得接受 B 工作区签发的令牌");

        useWorkspace(workspaceB);
        assertTrue(Files.isRegularFile(workspaceB.directory().resolve("backups").resolve("manual-B.zip")));
        assertFalse(Files.exists(workspaceB.directory().resolve("backups").resolve("manual-A.zip")));
        assertTrue(PhotoVaultKeyStore.keyPath().toAbsolutePath().normalize()
                .startsWith(workspaceB.directory().toAbsolutePath().normalize()));
        assertTrue(PhotoVault.verify(photos.get("B")));
        assertEquals("photo-B", new String(PhotoVault.decryptToBytes(photos.get("B")),
                StandardCharsets.UTF_8));
        assertFalse(PhotoVault.verify(photos.get("A")), "B 工作区的密钥不能解开 A 工作区的照片");
        assertEquals("REMOVE_SET", new ProposalStorage().find("prop-B").orElseThrow().kind());
        assertTrue(new ProposalStorage().find("prop-A").isEmpty());
        ApiDeviceTokenStore tokenStoreB = new ApiDeviceTokenStore(workspaceB.directory(),
                workspaceB.id(), workspaceB.displayName());
        assertTrue(tokenStoreB.validate(tokens.get("B")).isPresent());
        assertTrue(tokenStoreB.validate(tokens.get("A")).isEmpty());
    }
}