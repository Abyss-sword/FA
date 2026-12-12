package identity;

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
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import application.TrainingApplicationService;
import application.identity.AccountIdentity;
import application.identity.DeviceIdentity;
import application.identity.Entitlement;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceContext;
import application.identity.WorkspaceRegistry;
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
 * 本地身份注册表（identity.db）测试：账号/工作区/绑定/设备/授权/迁移记录 CRUD，
 * 以及身份库与业务库的物理分离。
 *
 * <p>每个测试使用独立临时根目录，绝不读写真实 %APPDATA%；测试结束时清理属性并重置所有静态状态。</p>
 */
class WorkspaceRegistryTest {

    @TempDir
    Path tempDir;

    private Path root;
    private IdentityDatabase identityDatabase;
    private WorkspaceRegistry registry;

    @BeforeEach
    void setUp() {
        root = tempDir.resolve("root");
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, root.toString());
        resetRuntimeState();
        identityDatabase = new IdentityDatabase(root.resolve("identity.db"));
        identityDatabase.initialize();
        registry = new WorkspaceRegistry(identityDatabase, root);
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        WorkspaceContext.clearForTesting();
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    private static void resetRuntimeState() {
        WorkspaceContext.clearForTesting();
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("账号：本地账号与云账号可创建、查询、更新登录时间")
    void accountCrud() {
        AccountIdentity local = registry.createLocalAccount("本机用户");
        assertNotNull(local.id());
        assertTrue(local.id().startsWith("acc-"));
        assertTrue(local.local());
        assertEquals(AccountIdentity.STATUS_ACTIVE, local.status());
        assertEquals("本机用户", local.displayName());

        AccountIdentity cloud = registry.createAccount(AccountIdentity.KIND_CLOUD, "云端用户",
                "user@example.com", "sub-123", "https://issuer.example.com");
        assertTrue(cloud.cloud());
        assertEquals("user@example.com", cloud.email());
        assertEquals("sub-123", cloud.externalSubject());
        assertEquals("https://issuer.example.com", cloud.issuer());

        assertEquals(2, registry.listAccounts().size());
        assertEquals(local.id(), registry.findAccount(local.id()).orElseThrow().id());
        assertEquals(cloud.id(), registry.findAccount(cloud.id()).orElseThrow().id());
        assertTrue(registry.findAccount("acc-not-exists").isEmpty());
        assertTrue(registry.findAccount("  ").isEmpty());

        String before = registry.findAccount(local.id()).orElseThrow().lastLoginAt();
        registry.touchAccountLogin(local.id());
        String after = registry.findAccount(local.id()).orElseThrow().lastLoginAt();
        assertNotNull(after);
        assertFalse(Instant.parse(after).isBefore(Instant.parse(before)),
                "登录时间应更新（不早于原值）");
    }

    @Test
    @DisplayName("工作区：PROVISIONING→VERIFIED 生命周期、改名/归档/当前工作区持久化与业务版本回写")
    void workspaceCrudAndActivePersistence() throws Exception {
        AccountIdentity account = registry.createLocalAccount("工作区用户");
        LocalWorkspace first = registry.createWorkspace("工作区 A", account.id());
        assertTrue(Files.isDirectory(first.directory()));
        assertEquals(root.resolve("workspaces").toAbsolutePath().normalize(),
                first.directory().getParent().toAbsolutePath().normalize());
        assertEquals(LocalWorkspace.STATE_PROVISIONING, first.state(),
                "新工作区必须先落 PROVISIONING，不能直接 ACTIVE");
        assertFalse(first.active(), "PROVISIONING 工作区不得被激活");
        assertTrue(registry.listActiveWorkspaces().isEmpty(),
                "列表/选择只认 VERIFIED");
        assertThrows(IllegalArgumentException.class,
                () -> registry.setActiveWorkspace(first.id()),
                "未验证工作区不能设为当前工作区");
        assertEquals(0, first.businessSchemaVersion());
        assertEquals(account.id(), first.createdByAccountId());

        registry.markWorkspaceVerified(first.id(), 0);
        assertEquals(LocalWorkspace.STATE_VERIFIED,
                registry.findWorkspace(first.id()).orElseThrow().state());

        LocalWorkspace second = registry.createWorkspace("工作区 B", account.id(), "custom-dir-b");
        assertEquals(root.resolve("workspaces").resolve("custom-dir-b")
                .toAbsolutePath().normalize(), second.directory());
        assertEquals(2, registry.listWorkspaces().size());
        assertEquals(1, registry.listActiveWorkspaces().size());
        registry.markWorkspaceVerified(second.id(), 0);
        assertEquals(2, registry.listActiveWorkspaces().size());

        registry.renameWorkspace(second.id(), "工作区 B（改名）");
        assertEquals("工作区 B（改名）", registry.findWorkspace(second.id()).orElseThrow().displayName());

        registry.setActiveWorkspace(first.id());
        assertEquals(first.id(), registry.activeWorkspace().orElseThrow().id());

        WorkspaceRegistry reopened = new WorkspaceRegistry(
                new IdentityDatabase(root.resolve("identity.db")), root);
        assertEquals(first.id(), reopened.activeWorkspace().orElseThrow().id(),
                "active workspace 必须持久化在 identity.db，而不是仅存在内存");

        registry.updateBusinessSchemaVersion(first.id(), Database.SCHEMA_VERSION);
        assertEquals(Database.SCHEMA_VERSION,
                registry.findWorkspace(first.id()).orElseThrow().businessSchemaVersion());

        registry.touchWorkspaceOpened(first.id());
        assertNotNull(registry.findWorkspace(first.id()).orElseThrow().lastOpenedAt());

        assertTrue(registry.findByDirectory(first.directory()).isPresent());
        assertEquals(first.id(), registry.findByDirectory(first.directory()).orElseThrow().id());
        assertTrue(registry.findByDirectory(tempDir.resolve("nowhere")).isEmpty());

        registry.setActiveWorkspace(second.id());
        registry.archiveWorkspace(second.id());
        assertFalse(registry.findWorkspace(second.id()).orElseThrow().active());
        assertEquals(1, registry.listActiveWorkspaces().size());
        assertTrue(registry.activeWorkspace().isEmpty(),
                "归档当前工作区必须同步清空 active 指针");
        assertThrows(IllegalArgumentException.class,
                () -> registry.setActiveWorkspace(second.id()),
                "归档工作区不能设为当前工作区");
    }

    @Test
    @DisplayName("账号与工作区绑定：绑定/更新角色/解绑与双向查询")
    void bindAndUnbind() {
        AccountIdentity account = registry.createLocalAccount("绑定用户");
        LocalWorkspace workspace = registry.createWorkspace("绑定工作区", account.id());

        registry.bind(account.id(), workspace.id(), "OWNER");
        assertEquals(1, registry.listWorkspacesForAccount(account.id()).size());
        assertEquals(workspace.id(), registry.listWorkspacesForAccount(account.id()).get(0).id());
        assertEquals(1, registry.listAccountsForWorkspace(workspace.id()).size());

        registry.bind(account.id(), workspace.id(), "VIEWER");
        assertEquals(1, registry.listWorkspacesForAccount(account.id()).size());

        registry.unbind(account.id(), workspace.id());
        assertTrue(registry.listWorkspacesForAccount(account.id()).isEmpty());
        assertTrue(registry.listAccountsForWorkspace(workspace.id()).isEmpty());
    }

    @Test
    @DisplayName("设备身份：登记、按工作区列出、注销")
    void deviceRegisterAndRevoke() {
        AccountIdentity account = registry.createLocalAccount("设备用户");
        LocalWorkspace workspaceA = registry.createWorkspace("设备工作区 A", account.id());
        LocalWorkspace workspaceB = registry.createWorkspace("设备工作区 B", account.id());

        DeviceIdentity device = registry.registerDevice(account.id(), workspaceA.id(),
                "Pixel 9", "Android");
        assertTrue(device.active());
        assertEquals(workspaceA.id(), device.workspaceId());
        assertEquals("Pixel 9", device.name());
        assertEquals(1, registry.listDevices(workspaceA.id()).size());
        assertTrue(registry.listDevices(workspaceB.id()).isEmpty(), "设备只在登记的工作区内可见");

        registry.revokeDevice(device.id());
        DeviceIdentity revoked = registry.listDevices(workspaceA.id()).get(0);
        assertFalse(revoked.active());
        assertTrue(revoked.revoked());

        registry.registerDevice(null, workspaceB.id(), "离线设备", null);
        assertEquals(1, registry.listDevices(workspaceB.id()).size());
        assertEquals(1, registry.listDevices(workspaceA.id()).size());
    }

    @Test
    @DisplayName("功能授权：按工作区+功能 upsert，重复授予只更新状态与来源")
    void entitlementUpsert() {
        AccountIdentity account = registry.createLocalAccount("授权用户");
        LocalWorkspace workspace = registry.createWorkspace("授权工作区", account.id());

        registry.grantEntitlement(workspace.id(), account.id(), Entitlement.FEATURE_LOCAL_CORE,
                Entitlement.STATUS_ACTIVE, "LOCAL_DEFAULT");
        List<Entitlement> first = registry.listEntitlements(workspace.id());
        assertEquals(1, first.size());
        assertTrue(first.get(0).active());
        assertEquals("LOCAL_DEFAULT", first.get(0).source());

        registry.grantEntitlement(workspace.id(), account.id(), Entitlement.FEATURE_LOCAL_CORE,
                Entitlement.STATUS_DISABLED, "TEST_OVERRIDE");
        List<Entitlement> updated = registry.listEntitlements(workspace.id());
        assertEquals(1, updated.size(), "同一工作区同一功能只能有一行（upsert）");
        assertFalse(updated.get(0).active());
        assertEquals("TEST_OVERRIDE", updated.get(0).source());

        registry.grantEntitlement(workspace.id(), account.id(), Entitlement.FEATURE_CLOUD_SYNC,
                Entitlement.STATUS_ACTIVE, "LOCAL_DEFAULT");
        assertEquals(2, registry.listEntitlements(workspace.id()).size());
        assertTrue(registry.listEntitlements("ws-missing").isEmpty());
    }

    @Test
    @DisplayName("迁移记录：创建 RUNNING、更新 VERIFIED/FAILED、按来源查最新、列表")
    void migrationRecordCrud() throws Exception {
        LocalWorkspace workspace = registry.createWorkspace("迁移记录工作区", null);

        WorkspaceRegistry.MigrationRecord running = registry.createMigration(root.toString(),
                workspace.id());
        assertEquals(WorkspaceRegistry.MigrationRecord.STATUS_RUNNING, running.status());
        assertNull(running.finishedAt());
        assertNull(running.sourceSchema());
        assertNotNull(running.startedAt());

        registry.updateMigration(running.id(), WorkspaceRegistry.MigrationRecord.STATUS_VERIFIED,
                Database.SCHEMA_VERSION, Database.SCHEMA_VERSION, "sha-source", "sha-target",
                null, "{\"integrity\":\"ok\"}");
        WorkspaceRegistry.MigrationRecord verified = registry.findMigration(running.id()).orElseThrow();
        assertEquals(WorkspaceRegistry.MigrationRecord.STATUS_VERIFIED, verified.status());
        assertEquals(Integer.valueOf(Database.SCHEMA_VERSION), verified.sourceSchema());
        assertEquals(Integer.valueOf(Database.SCHEMA_VERSION), verified.targetSchema());
        assertEquals("sha-source", verified.sourceDbSha256());
        assertEquals("sha-target", verified.targetDbSha256());
        assertNotNull(verified.finishedAt());
        assertNull(verified.error());
        assertTrue(verified.detailsJson().contains("integrity"));

        Thread.sleep(20L);
        WorkspaceRegistry.MigrationRecord failed = registry.createMigration(root.toString(), null);
        registry.updateMigration(failed.id(), WorkspaceRegistry.MigrationRecord.STATUS_FAILED,
                null, null, null, null, "模拟失败", null);
        assertEquals(failed.id(), registry.findLatestMigration(root.toString()).orElseThrow().id());
        assertEquals(2, registry.listMigrations().size());
        assertTrue(registry.findMigration("mig-missing").isEmpty());
    }

    @Test
    @DisplayName("身份库与业务库分离：identity.db 在根目录，业务表只在该工作区目录")
    void identityAndBusinessDatabaseSeparated() throws Exception {
        AccountIdentity account = registry.createLocalAccount("分离用户");
        LocalWorkspace workspace = WorkspaceBootstrap.createDefaultWorkspace(
                registry, account, "分离工作区");

        Path identityFile = root.resolve("identity.db");
        assertTrue(Files.isRegularFile(identityFile), "identity.db 必须位于数据根目录");
        assertFalse(Files.exists(root.resolve("fitness_analyzer.db")),
                "进入工作区模式后根目录不应新建业务库（旧库只在迁移前存在）");

        WorkspaceBootstrap.activate(registry, workspace, account, WorkspaceContext.MODE_LOCAL_ACCOUNT);
        Database.resetForTesting();
        Database.initialize();

        Path businessFile = workspace.databaseFile();
        assertTrue(Files.isRegularFile(businessFile), "业务库必须落在工作区目录内");
        assertEquals(businessFile.toAbsolutePath().normalize(),
                StoragePaths.dbPath().toAbsolutePath().normalize());
        assertEquals(workspace.id(), WorkspaceContext.current().workspaceId());

        TrainingPlan plan = new TrainingPlan("分离验证计划");
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        plan.addExercise(squat);
        TrainingSession session = new TrainingSession(LocalDate.of(2026, 11, 5));
        session.setClientId("separated-session");
        session.addRecord(new TrainingRecord(squat, List.of(new TrainingSet(100.0, 5)), 8, 0));
        plan.addSession(session);
        new TrainingApplicationService().finishSession(plan, session, null);

        Set<String> identityTables = tables(identityFile);
        Set<String> businessTables = tables(businessFile);
        assertTrue(identityTables.contains("account"), "身份库应有 account 表");
        assertTrue(identityTables.contains("workspace"), "身份库应有 workspace 表");
        assertTrue(identityTables.contains("workspace_migration"), "身份库应有迁移记录表");
        assertTrue(identityTables.contains("entitlement"), "身份库应有授权表");
        assertFalse(identityTables.contains("training_plan"), "身份库不得包含训练业务表");
        assertFalse(identityTables.contains("training_session"), "身份库不得包含训练业务表");

        assertTrue(businessTables.contains("training_plan"), "业务库应有训练计划表");
        assertTrue(businessTables.contains("training_session"), "业务库应有训练会话表");
        assertFalse(businessTables.contains("workspace_migration"),
                "业务库不得包含身份迁移记录表");
        assertFalse(businessTables.contains("account_workspace_binding"),
                "业务库不得包含账号绑定表");

        try (Connection connection = DriverManager.getConnection(sqliteUrl(identityFile));
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM workspace")) {
            assertTrue(rs.next());
            assertEquals(1, rs.getInt(1), "业务写入不得影响身份库工作区记录");
        }
    }

    private static String sqliteUrl(Path file) {
        return "jdbc:sqlite:" + file.toAbsolutePath().normalize().toString().replace('\\', '/');
    }

    private static Set<String> tables(Path databaseFile) throws Exception {
        Set<String> result = new LinkedHashSet<>();
        try (Connection connection = DriverManager.getConnection(sqliteUrl(databaseFile));
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(
                     "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'")) {
            while (rs.next()) {
                result.add(rs.getString(1).toLowerCase());
            }
        }
        return result;
    }
}