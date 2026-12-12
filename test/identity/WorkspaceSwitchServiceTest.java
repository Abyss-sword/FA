package identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

import application.TrainingApplicationService;
import application.identity.AccountIdentity;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceContext;
import application.identity.WorkspaceRegistry;
import application.identity.WorkspaceSwitchService;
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
import storage.Database;
import storage.TrainingSessionStorage;
import storage.identity.IdentityDatabase;
import util.StoragePaths;

/**
 * 工作区切换测试（3.4-B A：真进程边界下的安全重启）。
 *
 * <p>旧进程只持久化“下次启动工作区”并停止运行时资源：不激活目标目录、不初始化目标库、
 * 旧 StoragePaths 仍指向旧目录、运行上下文被清空。新进程通过 bootstrap 重新校验 VERIFIED 后激活。</p>
 */
class WorkspaceSwitchServiceTest {

    private static final LocalDate DATA_DATE = LocalDate.of(2026, 11, 7);
    private static final String PLAN_NAME = "Switch Plan";

    @TempDir
    Path tempDir;

    private Path root;
    private WorkspaceRegistry registry;
    private LocalWorkspace workspaceA;
    private LocalWorkspace workspaceB;

    @BeforeEach
    void setUp() {
        root = tempDir.resolve("root");
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, root.toString());
        resetRuntimeState();
        IdentityDatabase identityDatabase = new IdentityDatabase(root.resolve("identity.db"));
        identityDatabase.initialize();
        registry = new WorkspaceRegistry(identityDatabase, root);
        AccountIdentity account = registry.createLocalAccount("切换测试用户");
        workspaceA = WorkspaceBootstrap.createDefaultWorkspace(registry, account, "切换工作区 A");
        workspaceB = WorkspaceBootstrap.createDefaultWorkspace(registry, account, "切换工作区 B");
        seedWorkspace(workspaceA, "switch-A", "深蹲", MuscleGroup.LEGS, 100.0);
        seedWorkspace(workspaceB, "switch-B", "卧推", MuscleGroup.CHEST, 60.0);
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
    }

    private void useWorkspace(LocalWorkspace workspace) {
        WorkspaceBootstrap.activate(registry, workspace, null, WorkspaceContext.MODE_LOCAL);
        Database.resetForTesting();
        Database.initialize();
        registry.updateBusinessSchemaVersion(workspace.id(), Database.getSchemaVersion());
        registry.markWorkspaceVerified(workspace.id(), Database.getSchemaVersion());
    }

    private void seedWorkspace(LocalWorkspace workspace, String clientId, String exerciseName,
                               MuscleGroup muscleGroup, double weight) {
        useWorkspace(workspace);
        TrainingPlan plan = new TrainingPlan(PLAN_NAME);
        Exercise exercise = new Exercise(exerciseName, muscleGroup, ExerciseType.WEIGHTED);
        plan.addExercise(exercise);
        TrainingSession session = new TrainingSession(DATA_DATE);
        session.setClientId(clientId);
        session.setStatus(TrainingSession.STATUS_COMPLETED);
        session.addRecord(new TrainingRecord(exercise,
                java.util.List.of(new TrainingSet(weight, 5)), 8, 0));
        plan.addSession(session);
        new TrainingApplicationService().finishSession(plan, session, null);
    }

    @Test
    @DisplayName("切换只持久化下次启动目标：旧进程 StoragePaths/业务库不动、上下文清空、目标库字节不变")
    void switchOnlyPersistsTargetWithoutActivatingIt() throws Exception {
        Path oldDir = StoragePaths.activeDirOrNull().toAbsolutePath().normalize();
        assertEquals(workspaceA.directory().toAbsolutePath().normalize(), oldDir);
        String targetDbHashBefore = sha256(workspaceB.databaseFile());

        List<String> portCalls = new ArrayList<>();
        WorkspaceSwitchService.Ports ports = new WorkspaceSwitchService.Ports() {
            @Override
            public void persistDraftsAndStopBackgroundTasks() {
                portCalls.add("stop-background");
            }

            @Override
            public void closeLanApi() {
                portCalls.add("close-lan-api");
            }

            @Override
            public void clearCaches() {
                portCalls.add("clear-caches");
            }

            @Override
            public void requestProcessRestart(LocalWorkspace target) {
                portCalls.add("restart");
            }
        };

        WorkspaceSwitchService.Outcome outcome =
                WorkspaceSwitchService.switchTo(registry, workspaceB, ports);

        assertTrue(outcome.accepted(), outcome.message());
        assertNotNull(outcome.target());
        assertEquals(workspaceB.id(), outcome.target().id());
        assertEquals(List.of("stop-background", "close-lan-api", "clear-caches", "restart"),
                portCalls, "必须先停后台/Agent/Pi，再关 LAN API，再 checkpoint 关库/清缓存，最后请求退出");
        assertTrue(outcome.message().contains("下次启动"),
                "完成信息不得声称已经在旧进程切换到新工作区：" + outcome.message());

        // 只持久化“下次启动工作区”。
        assertEquals(workspaceB.id(), registry.activeWorkspace().orElseThrow().id());
        assertEquals(oldDir, StoragePaths.activeDirOrNull().toAbsolutePath().normalize(),
                "旧进程 StoragePaths 必须仍指向旧目录，禁止提前 activate 目标");
        assertNull(WorkspaceContext.current(), "切换请求后旧上下文必须清空");
        assertEquals(targetDbHashBefore, sha256(workspaceB.databaseFile()),
                "旧进程不得初始化/改写目标工作区业务库");

        // 新进程：重新 bootstrap 校验 VERIFIED → activate → Database.initialize。
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        WorkspaceContext.clearForTesting();
        WorkspaceBootstrap.Result restarted = WorkspaceBootstrap.prepare(root);
        assertFalse(restarted.firstRun());
        assertFalse(restarted.legacyFallback());
        assertNotNull(restarted.activeWorkspace());
        assertEquals(workspaceB.id(), restarted.activeWorkspace().id(),
                "新进程应加载持久化的下次启动工作区（且必须 VERIFIED）");
        WorkspaceBootstrap.activate(restarted.registry(), restarted.activeWorkspace(), null,
                WorkspaceContext.MODE_LOCAL);
        Database.initialize();
        restarted.registry().markWorkspaceVerified(workspaceB.id(), Database.getSchemaVersion());

        assertEquals(workspaceB.directory().toAbsolutePath().normalize(),
                StoragePaths.activeDirOrNull().toAbsolutePath().normalize(),
                "新进程激活后业务目录才切到目标工作区");
        TrainingSessionStorage storage = new TrainingSessionStorage();
        TrainingSession sessionB = storage.loadSessionByClientId(PLAN_NAME, "switch-B");
        assertNotNull(sessionB, "新进程应能读到 B 的会话");
        assertEquals("卧推", sessionB.getRecords().get(0).getExercise().getName());
        assertNull(storage.loadSessionByClientId(PLAN_NAME, "switch-A"),
                "新进程连接只指向 B，不能读到 A");

        WorkspaceRegistry reopened = new WorkspaceRegistry(
                new IdentityDatabase(root.resolve("identity.db")), root);
        assertEquals(workspaceB.id(), reopened.activeWorkspace().orElseThrow().id());
    }

    @Test
    @DisplayName("目标非法/未验证/已归档/目录缺失/库损坏：accepted=false 且 active、StoragePaths、上下文保持 A")
    void invalidTargetsAreRejected() throws Exception {
        TrainingSessionStorage storage = new TrainingSessionStorage();
        String activeBefore = registry.activeWorkspace().orElseThrow().id();

        LocalWorkspace unregistered = new LocalWorkspace("ws-unregistered", "未登记",
                tempDir.resolve("nowhere"), LocalWorkspace.STATE_VERIFIED,
                "2026-01-01T00:00:00Z", null, 0, null);
        WorkspaceSwitchService.NoopPorts ports = new WorkspaceSwitchService.NoopPorts();
        WorkspaceSwitchService.Outcome unregisteredOutcome =
                WorkspaceSwitchService.switchTo(registry, unregistered, ports);
        assertFalse(unregisteredOutcome.accepted());
        assertTrue(unregisteredOutcome.message().contains("未登记"),
                "拒绝原因应明确指出未登记：" + unregisteredOutcome.message());
        assertFalse(ports.draftsHandled, "校验失败时不能触碰运行时端口");

        LocalWorkspace archived = WorkspaceBootstrap.createDefaultWorkspace(
                registry, null, "归档工作区");
        registry.archiveWorkspace(archived.id());
        WorkspaceSwitchService.Outcome archivedOutcome = WorkspaceSwitchService.switchTo(
                registry, archived, new WorkspaceSwitchService.NoopPorts());
        assertFalse(archivedOutcome.accepted());
        assertTrue(archivedOutcome.message().contains("归档"), archivedOutcome.message());

        LocalWorkspace missing = WorkspaceBootstrap.createDefaultWorkspace(
                registry, null, "目录缺失工作区");
        deleteRecursively(missing.directory());
        WorkspaceSwitchService.Outcome missingOutcome = WorkspaceSwitchService.switchTo(
                registry, missing, new WorkspaceSwitchService.NoopPorts());
        assertFalse(missingOutcome.accepted());
        assertTrue(missingOutcome.message().contains("目录不存在"), missingOutcome.message());

        LocalWorkspace unverified = registry.createWorkspace("未验证工作区", null);
        WorkspaceSwitchService.Outcome unverifiedOutcome = WorkspaceSwitchService.switchTo(
                registry, unverified, new WorkspaceSwitchService.NoopPorts());
        assertFalse(unverifiedOutcome.accepted());
        assertTrue(unverifiedOutcome.message().contains("尚未通过校验"),
                unverifiedOutcome.message());

        LocalWorkspace corrupt = WorkspaceBootstrap.createDefaultWorkspace(
                registry, null, "库损坏工作区");
        Files.write(corrupt.databaseFile(), "not a sqlite database".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        WorkspaceSwitchService.Outcome corruptOutcome = WorkspaceSwitchService.switchTo(
                registry, corrupt, new WorkspaceSwitchService.NoopPorts());
        assertFalse(corruptOutcome.accepted());
        assertTrue(corruptOutcome.message().contains("校验失败"), corruptOutcome.message());

        assertEquals(activeBefore, registry.activeWorkspace().orElseThrow().id());
        assertEquals(workspaceA.directory().toAbsolutePath().normalize(),
                StoragePaths.activeDirOrNull().toAbsolutePath().normalize());
        assertEquals(workspaceA.id(), WorkspaceContext.current().workspaceId());
        assertNotNull(storage.loadSessionByClientId(PLAN_NAME, "switch-A"));
    }

    @Test
    @DisplayName("切换端口失败：accepted=false，恢复 active/上下文为 A，且 A 的库仍可读")
    void failureInsidePortsRollsBack() {
        WorkspaceSwitchService.Ports failingPorts = new WorkspaceSwitchService.Ports() {
            boolean draftsHandled;

            @Override
            public void persistDraftsAndStopBackgroundTasks() {
                draftsHandled = true;
            }

            @Override
            public void closeLanApi() {
                throw new IllegalStateException("LAN 关闭失败（测试注入）");
            }

            @Override
            public void clearCaches() {
            }

            @Override
            public void requestProcessRestart(LocalWorkspace target) {
            }
        };

        WorkspaceSwitchService.Outcome outcome =
                WorkspaceSwitchService.switchTo(registry, workspaceB, failingPorts);

        assertFalse(outcome.accepted());
        assertTrue(outcome.message().contains("已保持原工作区"), outcome.message());
        assertNull(outcome.target());
        assertEquals(workspaceA.id(), registry.activeWorkspace().orElseThrow().id(),
                "端口失败必须把 active 恢复为切换前的值");
        assertEquals(workspaceA.directory().toAbsolutePath().normalize(),
                StoragePaths.activeDirOrNull().toAbsolutePath().normalize());
        assertEquals(workspaceA.id(), WorkspaceContext.current().workspaceId());

        TrainingSessionStorage storage = new TrainingSessionStorage();
        TrainingSession sessionA = storage.loadSessionByClientId(PLAN_NAME, "switch-A");
        assertNotNull(sessionA, "回滚后业务库仍应指向 A");
        assertEquals("深蹲", sessionA.getRecords().get(0).getExercise().getName());
        assertNull(storage.loadSessionByClientId(PLAN_NAME, "switch-B"));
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

    private static void deleteRecursively(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(directory)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
    }
}
