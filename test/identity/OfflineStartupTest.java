package identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import application.TrainingApplicationService;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceContext;
import application.identity.WorkspaceSwitchService;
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
import storage.Database;
import storage.DietStorage;
import storage.TrainingSessionStorage;
import util.StoragePaths;

/**
 * 断网启动测试：身份/迁移/切换链路不得依赖网络，可在完全无外网的受限环境运行。
 *
 * <p>两层验证：</p>
 * <ul>
 *   <li>字节码层：启动链路相关类不引用 java.net / 第三方 HTTP 客户端，也不含 URL 常量；</li>
 *   <li>运行层：安装 {@link ProxySelector} 探针后完整执行“旧库迁移 → 激活 → 写入 → 新建工作区 → 切换”，
 *       探针一次都不应被调用（URLConnection 级网络出口为零）。</li>
 * </ul>
 */
class OfflineStartupTest {

    private static final LocalDate DATA_DATE = LocalDate.of(2026, 11, 8);

    /** 3.4-A 启动/迁移/切换链路上的类（含它们直接依赖的身份库与路径入口）。 */
    private static final String[] STARTUP_CLASSES = {
            "application.identity.AccountIdentity",
            "application.identity.LocalWorkspace",
            "application.identity.DeviceIdentity",
            "application.identity.Entitlement",
            "application.identity.WorkspaceContext",
            "application.identity.AuthenticationService",
            "application.identity.LocalAuthenticationService",
            "application.identity.AccountBindingService",
            "application.identity.EntitlementService",
            "application.identity.WorkspaceRegistry",
            "application.identity.WorkspaceMigrationService",
            "application.identity.WorkspaceBootstrap",
            "application.identity.WorkspaceSwitchService",
            "application.identity.WorkspacePaths",
            "application.identity.WorkspaceVerification",
            "storage.identity.IdentityDatabase",
            "storage.identity.IdentityStorageException",
            "storage.Database",
            "util.StoragePaths",
            "application.JsonLite",
            "util.AppLog"
    };

    private static final String[] FORBIDDEN_CONSTANTS = {
            "java/net/",
            "javax/net/",
            "okhttp3",
            "org/apache/http",
            "java/net/http"
    };

    @TempDir
    Path tempDir;

    private Path root;

    @BeforeEach
    void setUp() {
        root = tempDir.resolve("offline-root");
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
    }

    @Test
    @DisplayName("字节码审计：启动/迁移/切换类不引用任何网络 API 或 URL 常量")
    void startupClassesHaveNoNetworkReferences() throws Exception {
        ClassLoader loader = OfflineStartupTest.class.getClassLoader();
        for (String className : STARTUP_CLASSES) {
            String resource = className.replace('.', '/') + ".class";
            try (InputStream input = loader.getResourceAsStream(resource)) {
                assertNotNull(input, "测试 classpath 缺少编译产物：" + resource);
                String constantPool = new String(input.readAllBytes(), StandardCharsets.ISO_8859_1);
                for (String forbidden : FORBIDDEN_CONSTANTS) {
                    assertFalse(constantPool.contains(forbidden),
                            className + " 不得引用网络类：" + forbidden);
                }
                assertFalse(constantPool.contains("http://") || constantPool.contains("https://"),
                        className + " 不得包含 URL 常量（迁移/启动不应有外部调用）");
            }
        }
    }

    @Test
    @DisplayName("断网完整链路：旧库迁移→激活→写入→新建工作区→切换全程零网络出口")
    void fullStartupSequenceNeedsNoNetwork() throws Exception {
        // 1) 构造旧 V20 库（训练 + 饮食 + 草稿）
        Database.initialize();
        TrainingPlan plan = new TrainingPlan("离线计划");
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        plan.addExercise(squat);
        TrainingSession session = new TrainingSession(DATA_DATE);
        session.setClientId("offline-session");
        session.addRecord(new TrainingRecord(squat, List.of(new TrainingSet(100.0, 5)), 8, 0));
        plan.addSession(session);
        new TrainingApplicationService().finishSession(plan, session, null);
        new DietStorage().addEntry(DietEntry.newEntry(DATA_DATE, "早餐", "离线饮食",
                300, 20, 2, 15));
        new TrainingApplicationService().saveDraft("offline-draft", "离线计划", "{\"v\":1}");
        Database.resetForTesting();

        Path sourceDb = root.resolve("fitness_analyzer.db");
        String sourceSha = sha256(sourceDb);

        // 2) 安装网络出口探针：任何 URLConnection 级网络/代理选择都会被计数
        ProxySelector original = ProxySelector.getDefault();
        AtomicInteger proxySelections = new AtomicInteger();
        ProxySelector probe = new ProxySelector() {
            @Override
            public List<Proxy> select(URI uri) {
                proxySelections.incrementAndGet();
                return List.of(Proxy.NO_PROXY);
            }

            @Override
            public void connectFailed(URI uri, SocketAddress address, IOException failure) {
            }
        };
        ProxySelector.setDefault(probe);
        try {
            // 3) 迁移 + 激活 + 业务初始化
            WorkspaceBootstrap.Result migrated = WorkspaceBootstrap.prepare(root);
            assertTrue(migrated.migrated(), "旧库应完成迁移");
            LocalWorkspace workspace = migrated.activeWorkspace();
            assertNotNull(workspace);
            WorkspaceBootstrap.activate(migrated.registry(), workspace, null,
                    WorkspaceContext.MODE_LOCAL_ACCOUNT);
            Database.resetForTesting();
            Database.initialize();
            assertNotNull(new TrainingSessionStorage().loadSessionByClientId("离线计划",
                    "offline-session"));
            assertEquals("离线饮食", new DietStorage().entriesOn(DATA_DATE).get(0).name());

            // 4) 同一 root 新建第二工作区并请求安全切换（NoopPorts 只记录，不退出进程）。
            //    旧进程只持久化“下次启动工作区”：不激活目标目录、不初始化目标库。
            LocalWorkspace second = WorkspaceBootstrap.createDefaultWorkspace(
                    migrated.registry(), null, "离线第二工作区");
            Path oldDir = StoragePaths.activeDirOrNull().toAbsolutePath().normalize();
            WorkspaceSwitchService.NoopPorts ports = new WorkspaceSwitchService.NoopPorts();
            WorkspaceSwitchService.Outcome outcome =
                    WorkspaceSwitchService.switchTo(migrated.registry(), second, ports);
            assertTrue(outcome.accepted(), outcome.message());
            assertEquals(second.id(), migrated.registry().activeWorkspace().orElseThrow().id());
            assertEquals(oldDir, StoragePaths.activeDirOrNull().toAbsolutePath().normalize(),
                    "旧进程不得在切换时激活目标目录");
            assertNull(WorkspaceContext.current(), "切换请求后旧上下文必须清空");
            assertTrue(ports.restartRequested);

            // 5) 模拟新进程：重新 bootstrap → 校验 VERIFIED 后激活第二工作区 → 业务库初始化；
            //    第二工作区是全新空库，同样不需要网络即可初始化，且读不到旧工作区数据。
            StoragePaths.resetForTesting();
            Database.resetForTesting();
            WorkspaceContext.clearForTesting();
            WorkspaceBootstrap.Result restarted = WorkspaceBootstrap.prepare(root);
            assertNotNull(restarted.activeWorkspace());
            assertEquals(second.id(), restarted.activeWorkspace().id());
            WorkspaceBootstrap.activate(restarted.registry(), restarted.activeWorkspace(), null,
                    WorkspaceContext.MODE_LOCAL);
            Database.initialize();
            assertNull(new TrainingSessionStorage().loadSessionByClientId("离线计划",
                    "offline-session"));
            assertTrue(new DietStorage().entriesOn(DATA_DATE).isEmpty());
            assertEquals(second.id(), WorkspaceContext.current().workspaceId());
        } finally {
            ProxySelector.setDefault(original);
        }

        assertEquals(0, proxySelections.get(),
                "迁移/bootstrap/切换不得触发任何网络代理选择（零外部调用）");
        assertTrue(Files.isRegularFile(sourceDb), "迁移后旧库仍保留");
        assertEquals(sourceSha, sha256(sourceDb), "断网迁移后旧库字节不应改变");
    }

    private static String sha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = Files.newInputStream(file)) {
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