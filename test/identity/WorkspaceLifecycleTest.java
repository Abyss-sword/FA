package identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.Comparator;
import java.util.stream.Stream;

import application.identity.AccountIdentity;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceContext;
import application.identity.WorkspaceRegistry;
import storage.Database;
import storage.identity.IdentityDatabase;
import util.StoragePaths;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 工作区生命周期状态机与启动恢复测试（3.4-B A）。
 *
 * <p>覆盖：RUNNING 迁移启动 reconcile、PROVISIONING/MIGRATING 不激活、VERIFIED 但业务库损坏时 FAILED、
 * active 指向缺失目录时回退其他 VERIFIED、孤儿收养只登记 integrity ok 且 user_version 合理的库、
 * 迁移记录 VERIFIED + 目标库完整时修复 MIGRATING 工作区。</p>
 */
class WorkspaceLifecycleTest {

    @TempDir
    Path tempDir;

    private Path root;
    private WorkspaceRegistry registry;

    @BeforeEach
    void setUp() {
        root = tempDir.resolve("root");
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, root.toString());
        resetRuntimeState();
        IdentityDatabase identityDatabase = new IdentityDatabase(root.resolve("identity.db"));
        identityDatabase.initialize();
        registry = new WorkspaceRegistry(identityDatabase, root);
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

    @Test
    @DisplayName("启动 reconcile：RUNNING 迁移→FAILED、目标工作区→FAILED、active 指针不再指向它")
    void runningMigrationIsReconciledToFailedOnStartup() throws Exception {
        LocalWorkspace workspace = registry.createWorkspace("中断迁移工作区", null);
        registry.markWorkspaceMigrating(workspace.id());
        WorkspaceRegistry.MigrationRecord record = registry.createMigration(root.toString(),
                workspace.id());
        assertEquals(WorkspaceRegistry.MigrationRecord.STATUS_RUNNING, record.status());
        // 模拟旧版本/异常退出留下的 active 指针，指向未验证工作区。
        setMetaDirect("active_workspace_id", workspace.id());

        WorkspaceBootstrap.Result result = WorkspaceBootstrap.prepare(root);

        assertTrue(result.firstRun(), "没有其他可用工作区时应回到首次启动/选择流程");
        assertNull(result.activeWorkspace(), "中断迁移目标不能被当作当前工作区");
        WorkspaceRegistry.MigrationRecord reconciled = result.registry()
                .findMigration(record.id()).orElseThrow();
        assertEquals(WorkspaceRegistry.MigrationRecord.STATUS_FAILED, reconciled.status(),
                "RUNNING 记录在启动时必须收敛为 FAILED");
        assertNotNull(reconciled.error());
        LocalWorkspace stored = result.registry().findWorkspace(workspace.id()).orElseThrow();
        assertEquals(LocalWorkspace.STATE_FAILED, stored.state(),
                "中断迁移目标必须标 FAILED，绝不能激活");
        assertTrue(result.registry().activeWorkspace().isEmpty(),
                "active 指针必须清空，不得指向 FAILED 工作区");
        assertTrue(result.registry().listActiveWorkspaces().isEmpty());
    }

    @Test
    @DisplayName("PROVISIONING 未完成首次初始化：启动时标 FAILED，不会被选为当前工作区")
    void provisioningWorkspaceIsNeverLoaded() throws Exception {
        LocalWorkspace workspace = registry.createWorkspace("半成品工作区", null);
        assertEquals(LocalWorkspace.STATE_PROVISIONING, workspace.state());
        assertThrows(IllegalArgumentException.class,
                () -> registry.setActiveWorkspace(workspace.id()),
                "PROVISIONING 不能设为 active");
        setMetaDirect("active_workspace_id", workspace.id());

        WorkspaceBootstrap.Result result = WorkspaceBootstrap.prepare(root);

        assertTrue(result.firstRun());
        assertNull(result.activeWorkspace());
        assertEquals(LocalWorkspace.STATE_FAILED,
                result.registry().findWorkspace(workspace.id()).orElseThrow().state(),
                "上次进程在首次初始化前中断的 PROVISIONING 工作区必须收敛为 FAILED");
        assertTrue(result.registry().activeWorkspace().isEmpty());
        assertTrue(Files.isDirectory(workspace.directory()), "FAILED 目录保留供排障，不删除");
    }

    @Test
    @DisplayName("VERIFIED 但业务库损坏：启动校验失败标 FAILED、清 active、不加载")
    void corruptVerifiedWorkspaceIsMarkedFailed() throws Exception {
        LocalWorkspace workspace = WorkspaceBootstrap.createDefaultWorkspace(registry, null,
                "损坏工作区");
        registry.setActiveWorkspace(workspace.id());
        Files.write(workspace.databaseFile(), "not a sqlite database".getBytes(StandardCharsets.UTF_8));

        WorkspaceBootstrap.Result result = WorkspaceBootstrap.prepare(root);

        assertTrue(result.firstRun(), "没有其他可用工作区时回到首次启动流程（不回退加载损坏库）");
        assertNull(result.activeWorkspace());
        assertEquals(LocalWorkspace.STATE_FAILED,
                result.registry().findWorkspace(workspace.id()).orElseThrow().state());
        assertTrue(result.registry().activeWorkspace().isEmpty());
    }

    @Test
    @DisplayName("active 指向缺失目录：改选其他 VERIFIED 工作区，绝不加载缺失/未验证目录")
    void missingActiveDirectoryFallsBackToOtherVerifiedWorkspace() throws Exception {
        AccountIdentity account = registry.createLocalAccount("回退用户");
        LocalWorkspace first = WorkspaceBootstrap.createDefaultWorkspace(registry, account, "工作区 A");
        LocalWorkspace second = WorkspaceBootstrap.createDefaultWorkspace(registry, account, "工作区 B");
        registry.setActiveWorkspace(first.id());
        deleteRecursively(first.directory());

        WorkspaceBootstrap.Result result = WorkspaceBootstrap.prepare(root);

        assertFalse(result.firstRun());
        assertFalse(result.legacyFallback());
        assertNotNull(result.activeWorkspace());
        assertEquals(second.id(), result.activeWorkspace().id(),
                "active 目录缺失时应改选其他 VERIFIED 工作区");
        assertTrue(result.registry().activeWorkspace().isEmpty(),
                "prepare 阶段只选择，不把缺失目录重新写成 active");

        WorkspaceBootstrap.activate(result.registry(), result.activeWorkspace(), null,
                WorkspaceContext.MODE_LOCAL);
        assertEquals(second.directory().toAbsolutePath().normalize(),
                StoragePaths.activeDirOrNull().toAbsolutePath().normalize());
    }

    @Test
    @DisplayName("孤儿收养：integrity ok + user_version 合理 → VERIFIED；空库/无库不收养或标 FAILED")
    void orphanWorkspacesAreAdoptedOnlyWhenVerified() throws Exception {
        Path goodDirectory = root.resolve("workspaces").resolve("orphan-good");
        createValidBusinessDatabase(goodDirectory);
        Path badDirectory = root.resolve("workspaces").resolve("orphan-bad");
        Files.createDirectories(badDirectory);
        Files.createFile(badDirectory.resolve("fitness_analyzer.db"));
        Path emptyDirectory = root.resolve("workspaces").resolve("orphan-empty");
        Files.createDirectories(emptyDirectory);

        WorkspaceBootstrap.Result result = WorkspaceBootstrap.prepare(root);

        assertNotNull(result.activeWorkspace());
        assertEquals(goodDirectory.toAbsolutePath().normalize(),
                result.activeWorkspace().directory().toAbsolutePath().normalize(),
                "只有 integrity ok + user_version 合理的孤儿库能被收养并作为当前工作区");
        assertEquals(LocalWorkspace.STATE_VERIFIED, result.activeWorkspace().state());

        WorkspaceRegistry registry = result.registry();
        assertTrue(registry.findByDirectory(goodDirectory).isPresent());
        LocalWorkspace bad = registry.findByDirectory(badDirectory).orElseThrow();
        assertEquals(LocalWorkspace.STATE_FAILED, bad.state(),
                "空库（user_version=0）不是已初始化业务库，收养后必须 FAILED");
        assertTrue(registry.findByDirectory(emptyDirectory).isEmpty(),
                "没有业务库的目录不是工作区，跳过不登记");
        assertEquals(1, registry.listActiveWorkspaces().size());
    }

    @Test
    @DisplayName("MIGRATING + VERIFIED 迁移记录 + 目标库完整：启动 reconcile 修复为 VERIFIED")
    void migratingWorkspaceWithVerifiedRecordIsRecovered() throws Exception {
        LocalWorkspace workspace = registry.createWorkspace("恢复迁移工作区", null);
        registry.markWorkspaceMigrating(workspace.id());
        WorkspaceRegistry.MigrationRecord record = registry.createMigration(root.toString(),
                workspace.id());
        createValidBusinessDatabase(workspace.directory());
        registry.updateMigration(record.id(), WorkspaceRegistry.MigrationRecord.STATUS_VERIFIED,
                Database.SCHEMA_VERSION, Database.SCHEMA_VERSION, "source-sha", "target-sha", null,
                "{\"integrity\":\"ok\"}");

        WorkspaceBootstrap.Result result = WorkspaceBootstrap.prepare(root);

        assertFalse(result.firstRun());
        assertNotNull(result.activeWorkspace());
        assertEquals(workspace.id(), result.activeWorkspace().id());
        assertEquals(LocalWorkspace.STATE_VERIFIED, result.activeWorkspace().state(),
                "VERIFIED 迁移记录 + 目标库完整时，MIGRATING 工作区可恢复为 VERIFIED");
        assertEquals(WorkspaceRegistry.MigrationRecord.STATUS_VERIFIED,
                result.registry().findMigration(record.id()).orElseThrow().status());
    }

    @Test
    @DisplayName("3.4-A 旧 ACTIVE 状态升级：业务库完整 → VERIFIED 并继续作为当前工作区")
    void legacyActiveStateIsUpgradedToVerified() throws Exception {
        LocalWorkspace workspace = registry.createWorkspace("旧版工作区", null);
        createValidBusinessDatabase(workspace.directory());
        updateWorkspaceStateDirect(workspace.id(), LocalWorkspace.STATE_LEGACY_ACTIVE);
        setMetaDirect("active_workspace_id", workspace.id());

        WorkspaceBootstrap.Result result = WorkspaceBootstrap.prepare(root);

        assertFalse(result.firstRun(), "旧 ACTIVE 工作区升级后应可直接使用，不应回到首次启动");
        assertNotNull(result.activeWorkspace());
        assertEquals(workspace.id(), result.activeWorkspace().id());
        assertEquals(LocalWorkspace.STATE_VERIFIED, result.activeWorkspace().state(),
                "3.4-A 旧 ACTIVE 状态必须升级为 VERIFIED（业务库完整性复核通过）");
        assertEquals(Database.SCHEMA_VERSION, result.activeWorkspace().businessSchemaVersion());
        assertEquals(workspace.id(), result.registry().activeWorkspace().orElseThrow().id());
    }

    @Test
    @DisplayName("3.4-A 旧 ACTIVE 状态升级失败：业务库损坏 → FAILED、不加载、回首次启动")
    void corruptLegacyActiveStateBecomesFailed() throws Exception {
        LocalWorkspace workspace = registry.createWorkspace("旧版损坏工作区", null);
        Files.write(workspace.databaseFile(), "not a sqlite database".getBytes(StandardCharsets.UTF_8));
        updateWorkspaceStateDirect(workspace.id(), LocalWorkspace.STATE_LEGACY_ACTIVE);
        setMetaDirect("active_workspace_id", workspace.id());

        WorkspaceBootstrap.Result result = WorkspaceBootstrap.prepare(root);

        assertTrue(result.firstRun());
        assertNull(result.activeWorkspace());
        assertEquals(LocalWorkspace.STATE_FAILED,
                result.registry().findWorkspace(workspace.id()).orElseThrow().state(),
                "旧 ACTIVE 工作区库损坏时必须升级失败为 FAILED，不能继续加载");
        assertTrue(result.registry().activeWorkspace().isEmpty());
    }

    @Test
    @DisplayName("legacy 旧库 + 上次中断迁移：重启后重试到新工作区，半成品保持 FAILED 且不激活")
    void interruptedMigrationIsRetriedToNewWorkspace() throws Exception {
        seedLegacyDatabase();
        LocalWorkspace half = registry.createWorkspace("半成品", null);
        registry.markWorkspaceMigrating(half.id());
        WorkspaceRegistry.MigrationRecord running = registry.createMigration(root.toString(),
                half.id());

        WorkspaceBootstrap.Result result = WorkspaceBootstrap.prepare(root);

        assertTrue(result.migrated(), "旧库存在且无 VERIFIED 记录时必须重试迁移");
        assertNotNull(result.activeWorkspace());
        assertNotEquals(half.id(), result.activeWorkspace().id(),
                "重试必须落到新工作区，不能激活半成品");
        assertEquals(LocalWorkspace.STATE_VERIFIED, result.activeWorkspace().state());
        assertEquals(WorkspaceRegistry.MigrationRecord.STATUS_FAILED,
                result.registry().findMigration(running.id()).orElseThrow().status());
        assertEquals(LocalWorkspace.STATE_FAILED,
                result.registry().findWorkspace(half.id()).orElseThrow().state());
    }

    // ---------------------------------------------------------------- 夹具

    private void seedLegacyDatabase() throws Exception {
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:"
                + root.resolve("fitness_analyzer.db").toAbsolutePath().normalize()
                .toString().replace('\\', '/'));
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO diet_entry(entry_date, meal, name, calories,"
                    + " protein, carbs, fat, uuid, profile_id) VALUES('2026-12-05','早餐',"
                    + " 'legacy-diet', 300, 20, 2, 15, 'legacy-diet-uuid', '"
                    + Database.DEFAULT_PROFILE_ID + "')");
        }
        Database.resetForTesting();
        StoragePaths.resetForTesting();
    }

    /** 用一次真实业务库初始化在指定目录生成 schema v20 的库（模拟合法的孤儿/恢复目标）。 */
    private void createValidBusinessDatabase(Path workspaceDirectory) throws Exception {
        Files.createDirectories(workspaceDirectory);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, workspaceDirectory.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion());
        Database.resetForTesting();
        StoragePaths.resetForTesting();
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, root.toString());
    }

    private void updateWorkspaceStateDirect(String workspaceId, String state) throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:"
                + root.resolve("identity.db").toAbsolutePath().normalize()
                .toString().replace('\\', '/')); 
             PreparedStatement statement = connection.prepareStatement(
                     "UPDATE workspace SET state = ? WHERE id = ?")) {
            statement.setString(1, state);
            statement.setString(2, workspaceId);
            statement.executeUpdate();
        }
    }

    private void setMetaDirect(String key, String value) throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:"
                + root.resolve("identity.db").toAbsolutePath().normalize()
                .toString().replace('\\', '/'));
             PreparedStatement statement = connection.prepareStatement(
                     "INSERT INTO identity_meta(meta_key, meta_value) VALUES (?,?) "
                             + "ON CONFLICT(meta_key) DO UPDATE SET meta_value = excluded.meta_value")) {
            statement.setString(1, key);
            statement.setString(2, value);
            statement.executeUpdate();
        }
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
