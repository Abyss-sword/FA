package identity;

import app.SingleInstanceGuard;
import app.WorkspaceStartup;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceVerification;
import storage.Database;
import util.StoragePaths;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

/**
 * 新进程启动子进程：先获取根级单实例锁，再走 WorkspaceStartup 的“校验 VERIFIED → 激活 → 建库/复核”链路。
 *
 * <p>报告加载到的工作区、状态、业务库版本与训练会话条数，用于验证切换后新进程只加载目标工作区。</p>
 */
public final class StartupProbeMain {

    private StartupProbeMain() {
    }

    public static void main(String[] args) {
        if (args.length < 2) {
            System.err.println("usage: StartupProbeMain <rootDir> <reportFile>");
            System.exit(2);
        }
        Path root = Path.of(args[0]).toAbsolutePath().normalize();
        Path reportFile = Path.of(args[1]).toAbsolutePath().normalize();
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, root.toString());
        StoragePaths.resetForTesting();
        boolean locked = SingleInstanceGuard.acquire();
        try {
            WorkspaceStartup.Prepared prepared = WorkspaceStartup.prepare(null);
            if (prepared.exitRequested() || prepared.workspace() == null) {
                throw new IllegalStateException("启动编排未选中工作区：" + prepared.message());
            }
            Database.initialize();
            WorkspaceStartup.recordSchema(prepared);
            LocalWorkspace workspace = prepared.workspace();
            WorkspaceVerification.Result verification = WorkspaceVerification
                    .verifyAfterInitialization(root, workspace.directory());
            StringBuilder report = new StringBuilder();
            report.append("locked=").append(locked).append('\n');
            report.append("workspaceId=").append(registryId(prepared)).append('\n');
            report.append("workspaceState=").append(workspace.state()).append('\n');
            report.append("storageDir=").append(StoragePaths.activeDirOrNull().toAbsolutePath()
                    .normalize()).append('\n');
            report.append("integrityOk=").append(verification.ok()).append('\n');
            report.append("schemaVersion=").append(verification.schemaVersion()).append('\n');
            report.append("trainingSessions=").append(countTrainingSessions()).append('\n');
            Files.writeString(reportFile, report.toString(), StandardCharsets.UTF_8);
            System.out.println(report);
            System.exit(0);
        } catch (Throwable failure) {
            failure.printStackTrace();
            try {
                Files.writeString(reportFile, "error=" + failure + "\n", StandardCharsets.UTF_8);
            } catch (Exception ignored) {
                // 报告写失败时仅依赖 stderr
            }
            System.exit(3);
        } finally {
            SingleInstanceGuard.release();
        }
    }

    private static String registryId(WorkspaceStartup.Prepared prepared) {
        return prepared.workspace() == null ? "" : prepared.workspace().id();
    }

    private static int countTrainingSessions() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:"
                + StoragePaths.dbPath().toAbsolutePath().normalize().toString().replace('\\', '/'));
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM training_session")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }
}
