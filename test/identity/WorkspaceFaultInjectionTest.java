package identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;

import app.SingleInstanceGuard;
import application.TrainingApplicationService;
import application.identity.AccountIdentity;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceContext;
import application.identity.WorkspaceRegistry;
import application.identity.WorkspaceVerification;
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
import storage.identity.IdentityDatabase;
import util.StoragePaths;

/**
 * 真进程边界故障注入（3.4-B A）：迁移中强杀子进程、旧进程切换只持久化、新进程持锁后加载、跨进程单实例锁。
 *
 * <p>全部使用 {@link TempDir} 临时根目录与独立 JVM 子进程，不触碰真实 %APPDATA%，不运行 Maven。</p>
 */
class WorkspaceFaultInjectionTest {

    @TempDir
    Path tempDir;

    private Path root;

    @BeforeEach
    void setUp() {
        root = tempDir.resolve("root");
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, root.toString());
        resetRuntimeState();
        SingleInstanceGuard.release();
    }

    @AfterEach
    void tearDown() {
        SingleInstanceGuard.release();
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        resetRuntimeState();
    }

    private static void resetRuntimeState() {
        WorkspaceContext.clearForTesting();
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("杀进程@DB 已复制、业务文件未复制：重启→RUNNING/目标 FAILED、旧库哈希不变、重试成功且不激活半成品")
    void killAfterDbCopiedThenRestartRetriesSafely() throws Exception {
        killDuringMigrationAndRetry(WorkspaceMigrationProbePoints.DB_COPIED, false);
    }

    @Test
    @DisplayName("杀进程@文件复制中：重启→半成品 FAILED、旧库哈希不变、重试成功到新工作区")
    void killDuringFileCopyThenRestartRetriesSafely() throws Exception {
        killDuringMigrationAndRetry(WorkspaceMigrationProbePoints.FILES_STARTED, true);
    }

    private void killDuringMigrationAndRetry(WorkspaceMigrationProbePoints point,
                                             boolean expectPartialArtifact) throws Exception {
        Files.createDirectories(root);
        seedLegacyRootWithArtifacts();
        Path sourceDb = root.resolve("fitness_analyzer.db");
        String sourceSha = sha256(sourceDb);

        Path marker = tempDir.resolve("migration-marker-" + point.propertyValue + ".txt");
        Process process = TestJavaProcesses.builder("identity.MigrationProbeMain",
                List.of("-Dfitnessanalyzer.dataDir=" + root,
                        "-Dfa.migration.pauseAfter=" + point.propertyValue,
                        "-Dfa.migration.marker=" + marker,
                        "-Dfa.migration.pauseTimeoutMs=120000"),
                List.of(root.toString())).start();
        try {
            TestJavaProcesses.awaitFile(marker, 60000L);
        } catch (Exception waitFailure) {
            TestJavaProcesses.killForcibly(process);
            throw waitFailure;
        }
        TestJavaProcesses.killForcibly(process);
        assertEquals(sourceSha, sha256(sourceDb), "被杀进程不得改写旧库字节");

        // 杀进程后：迁移记录仍在 RUNNING、目标工作区 MIGRATING（未完成校验）。
        IdentityDatabase identity = new IdentityDatabase(root.resolve("identity.db"));
        identity.initialize();
        WorkspaceRegistry registry = new WorkspaceRegistry(identity, root);
        List<WorkspaceRegistry.MigrationRecord> migrations = registry.listMigrations();
        assertEquals(1, migrations.size(), "应留下一条迁移记录");
        WorkspaceRegistry.MigrationRecord running = migrations.get(0);
        assertEquals(WorkspaceRegistry.MigrationRecord.STATUS_RUNNING, running.status(),
                "强杀后迁移记录应停在 RUNNING，等待启动 reconcile");
        LocalWorkspace half = registry.findWorkspace(running.targetWorkspaceId()).orElseThrow();
        assertEquals(LocalWorkspace.STATE_MIGRATING, half.state());
        assertTrue(Files.isRegularFile(half.databaseFile()), "目标库副本应已写出（半成品）");
        if (expectPartialArtifact) {
            assertTrue(Files.isRegularFile(half.directory().resolve("photos").resolve("vault")
                    .resolve("legacy-photo.fapv")), "文件复制中暂停时应已复制出部分业务文件");
        }

        // 重启：reconcile 收敛 → 旧库 retry 到新工作区；半成品绝不激活。
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        WorkspaceContext.clearForTesting();
        WorkspaceBootstrap.Result restarted = WorkspaceBootstrap.prepare(root);

        assertTrue(restarted.migrated(), "旧库存在且无 VERIFIED 迁移记录，重启必须重试迁移");
        assertNotNull(restarted.activeWorkspace());
        assertNotEquals(half.id(), restarted.activeWorkspace().id(),
                "重试必须创建新工作区，绝不能激活半成品目标");
        assertEquals(LocalWorkspace.STATE_VERIFIED, restarted.activeWorkspace().state());
        assertEquals(WorkspaceRegistry.MigrationRecord.STATUS_FAILED,
                restarted.registry().findMigration(running.id()).orElseThrow().status(),
                "RUNNING 记录启动时必须标 FAILED");
        assertEquals(LocalWorkspace.STATE_FAILED,
                restarted.registry().findWorkspace(half.id()).orElseThrow().state(),
                "被强杀的目标工作区必须标 FAILED 而不是 VERIFIED");
        assertTrue(restarted.registry().activeWorkspace().isPresent());
        assertEquals(restarted.activeWorkspace().id(),
                restarted.registry().activeWorkspace().orElseThrow().id());
        assertEquals("ok", WorkspaceVerification.integrityCheck(
                restarted.activeWorkspace().databaseFile()), "重试后新工作区库必须完整");
        assertEquals(sourceSha, sha256(sourceDb), "重试迁移同样不得改写旧库字节");
        assertTrue(hasMigrationBackup(restarted.activeWorkspace()),
                "成功迁移应保留回滚副本（backup/migrations/legacy-source-*.db）");
    }

    @Test
    @DisplayName("旧进程切换只持久化：真实子进程 StoragePaths 仍指旧目录、目标空库 user_version 保持 0")
    void realProcessSwitchPersistsTargetWithoutInitializingIt() throws Exception {
        AccountIdentity account = null;
        IdentityDatabase identity = new IdentityDatabase(root.resolve("identity.db"));
        identity.initialize();
        WorkspaceRegistry registry = new WorkspaceRegistry(identity, root);
        account = registry.createLocalAccount("进程边界用户");
        LocalWorkspace workspaceA = WorkspaceBootstrap.createDefaultWorkspace(registry, account, "进程 A");
        LocalWorkspace workspaceB = WorkspaceBootstrap.createDefaultWorkspace(registry, account, "进程 B");
        seedWorkspace(registry, workspaceA, "proc-A");
        registry.setActiveWorkspace(workspaceA.id());
        resetRuntimeState();

        Path report = tempDir.resolve("switch-report.txt");
        Path switchLog = tempDir.resolve("switch-probe.log");
        ProcessBuilder switchBuilder = TestJavaProcesses.builder("identity.SwitchProbeMain",
                List.of("-Dfitnessanalyzer.dataDir=" + root),
                List.of(root.toString(), workspaceB.id(), report.toString()));
        switchBuilder.redirectOutput(switchLog.toFile());
        Process process = switchBuilder.start();
        if (!process.waitFor(120, TimeUnit.SECONDS)) {
            TestJavaProcesses.killForcibly(process);
            throw new AssertionError("切换子进程超时：\n" + Files.readString(switchLog));
        }
        String reportText = TestJavaProcesses.readReport(report, process);
        assertEquals(0, process.exitValue(), "切换子进程失败：\n" + reportText);

        assertTrue(reportText.contains("accepted=true"), reportText);
        assertTrue(reportText.contains("calls=persist-drafts-stop-tasks,close-lan-api,clear-caches,request-restart"),
                "停止顺序必须是：后台/Agent/Pi → LAN API → 缓存/上下文 → 请求退出：\n" + reportText);
        assertTrue(reportText.contains("activeId=" + workspaceB.id()), reportText);
        assertTrue(reportText.contains("storageDir=" + workspaceA.directory()
                .toAbsolutePath().normalize()), "旧进程 StoragePaths 必须仍指旧目录：\n" + reportText);
        assertTrue(reportText.contains("contextNull=true"), reportText);
        assertTrue(reportText.contains("targetUserVersion=0"),
                "旧进程不得初始化目标工作区业务库：\n" + reportText);
        assertTrue(reportText.contains("oldUserVersion=" + Database.SCHEMA_VERSION), reportText);

        // 新进程：先获取根级单实例锁，再验证 VERIFIED → 激活 → 建库/复核，只加载目标工作区。
        Path startupReport = tempDir.resolve("startup-report.txt");
        Path startupLog = tempDir.resolve("startup-probe.log");
        ProcessBuilder startupBuilder = TestJavaProcesses.builder("identity.StartupProbeMain",
                List.of("-Dfitnessanalyzer.dataDir=" + root),
                List.of(root.toString(), startupReport.toString()));
        startupBuilder.redirectOutput(startupLog.toFile());
        Process startup = startupBuilder.start();
        if (!startup.waitFor(120, TimeUnit.SECONDS)) {
            TestJavaProcesses.killForcibly(startup);
            throw new AssertionError("新进程启动 probe 超时：\n" + Files.readString(startupLog)
                    + "\n--- report ---\n"
                    + (Files.isRegularFile(startupReport) ? Files.readString(startupReport) : "<none>")
                    + "\n--- root files ---\n" + describeRoot());
        }
        String startupText = TestJavaProcesses.readReport(startupReport, startup);
        assertEquals(0, startup.exitValue(), "新进程启动失败：\n" + startupText);
        assertTrue(startupText.contains("locked=true"), startupText);
        assertTrue(startupText.contains("workspaceId=" + workspaceB.id()),
                "新进程必须加载持久化的下次启动工作区：\n" + startupText);
        assertTrue(startupText.contains("workspaceState=VERIFIED"), startupText);
        assertTrue(startupText.contains("storageDir=" + workspaceB.directory()
                .toAbsolutePath().normalize()), startupText);
        assertTrue(startupText.contains("integrityOk=true"), startupText);
        assertTrue(startupText.contains("schemaVersion=" + Database.SCHEMA_VERSION), startupText);
        assertTrue(startupText.contains("trainingSessions=0"),
                "目标工作区是全新空库，不得读到旧工作区数据：\n" + startupText);
    }

    @Test
    @DisplayName("根级单实例锁跨进程互斥：子进程持锁时父进程获取失败，子进程退出后可重新获取")
    void rootSingleInstanceLockIsCrossProcessExclusive() throws Exception {
        Files.createDirectories(root);
        Path ready = tempDir.resolve("lock-ready.txt");
        Process child = TestJavaProcesses.builder("identity.LockProbeMain",
                List.of("-Dfitnessanalyzer.dataDir=" + root),
                List.of(root.toString(), ready.toString())).start();
        try {
            TestJavaProcesses.awaitFile(ready, 60000L);
            assertTrue(Files.readString(ready, StandardCharsets.UTF_8).contains("acquired=true"),
                    "锁子进程应成功持有根级锁");
            assertFalse(SingleInstanceGuard.acquire(),
                    "子进程持锁时父进程不得获取同一数据根的单实例锁");
            assertFalse(SingleInstanceGuard.awaitLockFileReleasable(300L),
                    "持锁期间锁文件不应可被重新锁定");
        } finally {
            TestJavaProcesses.killForcibly(child);
        }
        assertTrue(SingleInstanceGuard.awaitLockFileReleasable(15000L),
                "子进程退出后根级锁文件应可重新锁定");
        assertTrue(SingleInstanceGuard.acquire());
        assertTrue(SingleInstanceGuard.isHeld());
        SingleInstanceGuard.release();
    }

    // ---------------------------------------------------------------- 夹具

    private enum WorkspaceMigrationProbePoints {
        DB_COPIED("db-copied"),
        FILES_STARTED("files-started");

        private final String propertyValue;

        WorkspaceMigrationProbePoints(String propertyValue) {
            this.propertyValue = propertyValue;
        }
    }

    private void seedLegacyRootWithArtifacts() throws Exception {
        resetRuntimeState();
        Database.initialize();
        try (Connection connection = DriverManager.getConnection(sqliteUrl(root.resolve("fitness_analyzer.db")));
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO diet_entry(entry_date, meal, name, calories,"
                    + " protein, carbs, fat, uuid, profile_id) VALUES('2026-12-05','早餐',"
                    + " 'legacy-diet', 300, 20, 2, 15, 'legacy-diet-uuid', '"
                    + Database.DEFAULT_PROFILE_ID + "')");
            statement.execute("PRAGMA wal_checkpoint(TRUNCATE)");
        }
        Database.resetForTesting();
        StoragePaths.resetForTesting();
        Files.writeString(root.resolve("app_prefs.properties"), "theme=dark" + System.lineSeparator(),
                StandardCharsets.UTF_8);
        Path photos = root.resolve("photos").resolve("vault");
        Files.createDirectories(photos);
        Files.write(photos.resolve("legacy-photo.fapv"), new byte[] { 1, 2, 3, 4 });
    }

    private void seedWorkspace(WorkspaceRegistry registry, LocalWorkspace workspace,
                               String clientId) {
        WorkspaceBootstrap.activate(registry, workspace, null, WorkspaceContext.MODE_LOCAL);
        Database.resetForTesting();
        Database.initialize();
        registry.updateBusinessSchemaVersion(workspace.id(), Database.getSchemaVersion());
        registry.markWorkspaceVerified(workspace.id(), Database.getSchemaVersion());
        TrainingPlan plan = new TrainingPlan("Fault Plan");
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        plan.addExercise(squat);
        TrainingSession session = new TrainingSession(LocalDate.of(2026, 12, 5));
        session.setClientId(clientId);
        session.setStatus(TrainingSession.STATUS_COMPLETED);
        session.addRecord(new TrainingRecord(squat,
                List.of(new TrainingSet(100.0, 5)), 8, 0));
        plan.addSession(session);
        new TrainingApplicationService().finishSession(plan, session, null);
    }

    private String describeRoot() {
        try (java.util.stream.Stream<Path> stream = Files.walk(root)) {
            return stream.map(path -> root.relativize(path).toString())
                    .limit(80).collect(java.util.stream.Collectors.joining("\n"));
        } catch (Exception failure) {
            return "describeRoot failed: " + failure;
        }
    }

    private static boolean hasMigrationBackup(LocalWorkspace workspace) throws Exception {
        Path directory = workspace.directory().resolve("backup").resolve("migrations");
        if (!Files.isDirectory(directory)) {
            return false;
        }
        try (java.util.stream.Stream<Path> stream = Files.list(directory)) {
            return stream.anyMatch(path -> path.getFileName().toString()
                    .startsWith("legacy-source-"));
        }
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
}
