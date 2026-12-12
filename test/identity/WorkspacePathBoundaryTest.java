package identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;

import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceContext;
import application.identity.WorkspaceRegistry;
import storage.Database;
import storage.identity.IdentityDatabase;
import util.StoragePaths;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 工作区路径边界 / 孤儿目录 / 数据目录回退测试（3.4-B A）。
 *
 * <p>要求：workspace.directory 只能是 root/workspaces 下的简单目录名；拒绝..、斜杠、绝对路径、
 * 符号链接逃逸；身份库被篡改为越界目录时不加载；StoragePaths 回退到 CWD 时身份/工作区仍在回退根下。</p>
 */
class WorkspacePathBoundaryTest {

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
    @DisplayName("createWorkspace directoryName 只允许简单名：..、斜杠、绝对路径、隐藏名全部拒绝")
    void createWorkspaceRejectsUnsafeDirectoryNames() throws Exception {
        String[] unsafe = {
                "..", ".", "../escape", "..\\escape", "a/b", "a\\b", ".hidden",
                tempDir.resolve("absolute-dir").toString(),
                root.resolve("workspaces").resolve("nested").toString()
        };
        for (String directoryName : unsafe) {
            assertThrows(IllegalArgumentException.class,
                    () -> registry.createWorkspace("非法目录", null, directoryName),
                    "必须拒绝非法工作区目录名：" + directoryName);
        }
        assertFalse(Files.exists(tempDir.resolve("escape")), "不得在 root/workspaces 之外创建目录");
        assertTrue(registry.listWorkspaces().isEmpty(), "被拒绝的创建不能留下登记记录");

        LocalWorkspace safe = registry.createWorkspace("合法目录", null, "custom-dir-1");
        assertEquals(root.resolve("workspaces").resolve("custom-dir-1").toAbsolutePath().normalize(),
                safe.directory());
        assertTrue(safe.verified() || safe.provisioning(), "合法目录名应能完成登记");
    }

    @Test
    @DisplayName("adoptWorkspace 拒绝 root/workspaces 之外的目录")
    void adoptWorkspaceRejectsDirectoryOutsideWorkspacesRoot() throws Exception {
        Path outside = tempDir.resolve("outside-workspace");
        Files.createDirectories(outside);
        assertThrows(IllegalArgumentException.class,
                () -> registry.adoptWorkspace(outside, "越界目录"));
        assertTrue(registry.listWorkspaces().isEmpty());
    }

    @Test
    @DisplayName("workspaces 根为符号链接时拒绝创建/收养（防整体逃逸到其他根）")
    void symlinkedWorkspacesRootIsRejected() throws Exception {
        Path linkedRoot = tempDir.resolve("linked-root");
        Files.createDirectories(linkedRoot);
        Path realWorkspaces = tempDir.resolve("real-workspaces-outside");
        Files.createDirectories(realWorkspaces);
        try {
            Files.createSymbolicLink(linkedRoot.resolve("workspaces"), realWorkspaces);
        } catch (UnsupportedOperationException | IOException | SecurityException unsupported) {
            Assumptions.assumeTrue(false, "当前环境不支持创建符号链接，跳过：" + unsupported);
        }
        IdentityDatabase linkedIdentity = new IdentityDatabase(linkedRoot.resolve("identity.db"));
        WorkspaceRegistry linkedRegistry = new WorkspaceRegistry(linkedIdentity, linkedRoot);
        assertThrows(IllegalArgumentException.class,
                () -> linkedRegistry.createWorkspace("符号链接根", null));
        assertFalse(Files.list(realWorkspaces).findAny().isPresent(),
                "不得通过符号链接在真实根之外创建工作区目录");
    }

    @Test
    @DisplayName("身份库被篡改为越界 directory：启动不加载，回到首次启动流程")
    void tamperedStoredDirectoryIsNotLoaded() throws Exception {
        LocalWorkspace workspace = WorkspaceBootstrap.createDefaultWorkspace(registry, null,
                "被篡改工作区");
        registry.setActiveWorkspace(workspace.id());
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:"
                + root.resolve("identity.db").toAbsolutePath().normalize()
                .toString().replace('\\', '/'));
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("UPDATE workspace SET directory = '..\\outside' WHERE id = '"
                    + workspace.id() + "'");
        }

        WorkspaceBootstrap.Result result = WorkspaceBootstrap.prepare(root);

        assertTrue(result.firstRun(), "越界记录必须被跳过，不能回退加载未验证目录");
        assertNull(result.activeWorkspace(), "越界目录不能被当作当前工作区加载");
        assertTrue(result.registry().activeWorkspace().isEmpty());
        assertTrue(result.registry().listActiveWorkspaces().isEmpty(),
                "越界记录绝不能进入可激活工作区列表");
        for (LocalWorkspace stored : result.registry().listWorkspaces()) {
            assertEquals(LocalWorkspace.STATE_FAILED, stored.state(),
                    "被篡改目录留下的物理目录即使被重新收养，也只能是 FAILED，不能是可激活状态");
        }
    }

    @Test
    @DisplayName("StoragePaths 回退 CWD：身份库/workspaces 建在回退根下，不引用其他根绝对路径")
    void storageFallbackBuildsIdentityUnderFallbackRoot() throws Exception {
        Path fallback = tempDir.resolve("cwd-fallback");
        Files.createDirectories(fallback);
        Path unusablePreferred = tempDir.resolve("preferred-is-a-file");
        Files.writeString(unusablePreferred, "not a directory");
        Path report = tempDir.resolve("fallback-report.txt");

        ProcessBuilder builder = TestJavaProcesses.builder("identity.FallbackProbeMain",
                List.of("-Dfitnessanalyzer.dataDir=" + unusablePreferred),
                List.of(unusablePreferred.toString(), report.toString()));
        builder.directory(fallback.toFile());
        Process process = builder.start();
        assertTrue(process.waitFor(120, java.util.concurrent.TimeUnit.SECONDS),
                "数据目录回退子进程超时");
        String reportText = TestJavaProcesses.readReport(report, process);
        assertEquals(0, process.exitValue(), "回退子进程失败：\n" + reportText);

        String expectedRoot = fallback.toAbsolutePath().normalize().toString();
        assertTrue(reportText.contains("root=" + expectedRoot), reportText);
        assertTrue(reportText.contains("cwdFallback=true"), reportText);
        assertTrue(reportText.contains("identityExists=true"), "身份库必须建在回退根下：\n" + reportText);
        assertTrue(reportText.contains("workspacesExists=true"),
                "workspaces 必须建在回退根下：\n" + reportText);
        assertTrue(reportText.contains("workspaceUnderRoot=true"),
                "工作区目录必须位于回退根的 workspaces 下：\n" + reportText);
        String workspaceDir = reportText.lines()
                .filter(line -> line.startsWith("workspaceDir="))
                .map(line -> line.substring("workspaceDir=".length()))
                .findFirst().orElseThrow();
        assertTrue(Path.of(workspaceDir).toAbsolutePath().normalize()
                        .startsWith(fallback.toAbsolutePath().normalize().resolve("workspaces")),
                "工作区不得引用其他根目录的绝对路径：" + workspaceDir);
    }
}
