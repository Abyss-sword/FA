package identity;

import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceContext;
import application.identity.WorkspaceRegistry;
import application.identity.WorkspaceSwitchService;
import application.identity.WorkspaceVerification;
import storage.Database;
import util.StoragePaths;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 真进程边界切换子进程：先按当前工作区初始化业务库，再调用 WorkspaceSwitchService。
 *
 * <p>报告字段用于断言旧进程在切换请求后仍指向旧目录、目标业务库未被初始化、上下文已清空。</p>
 */
public final class SwitchProbeMain {

    private SwitchProbeMain() {
    }

    public static void main(String[] args) {
        if (args.length < 3) {
            System.err.println("usage: SwitchProbeMain <rootDir> <targetWorkspaceId> <reportFile>");
            System.exit(2);
        }
        Path root = Path.of(args[0]).toAbsolutePath().normalize();
        String targetId = args[1];
        Path reportFile = Path.of(args[2]).toAbsolutePath().normalize();
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, root.toString());
        StoragePaths.resetForTesting();
        try {
            WorkspaceBootstrap.Result bootstrap = WorkspaceBootstrap.prepare(root);
            LocalWorkspace active = bootstrap.activeWorkspace();
            if (active == null) {
                throw new IllegalStateException("没有可激活的 VERIFIED 工作区");
            }
            WorkspaceRegistry registry = bootstrap.registry();
            WorkspaceBootstrap.activate(registry, active, null, WorkspaceContext.MODE_LOCAL);
            Database.initialize();
            registry.updateBusinessSchemaVersion(active.id(), Database.getSchemaVersion());
            registry.markWorkspaceVerified(active.id(), Database.getSchemaVersion());
            LocalWorkspace target = registry.findWorkspace(targetId)
                    .orElseThrow(() -> new IllegalStateException("目标工作区不存在：" + targetId));

            List<String> calls = new ArrayList<>();
            WorkspaceSwitchService.Ports ports = new WorkspaceSwitchService.Ports() {
                @Override
                public void persistDraftsAndStopBackgroundTasks() {
                    calls.add("persist-drafts-stop-tasks");
                }

                @Override
                public void closeLanApi() {
                    calls.add("close-lan-api");
                }

                @Override
                public void clearCaches() {
                    calls.add("clear-caches");
                }

                @Override
                public void requestProcessRestart(LocalWorkspace restartTarget) {
                    calls.add("request-restart");
                }
            };
            WorkspaceSwitchService.Outcome outcome = WorkspaceSwitchService.switchTo(
                    registry, target, ports);
            String storageDir = StoragePaths.activeDirOrNull() == null
                    ? "" : StoragePaths.activeDirOrNull().toAbsolutePath().normalize().toString();
            StringBuilder report = new StringBuilder();
            report.append("accepted=").append(outcome.accepted()).append('\n');
            report.append("message=").append(outcome.message()).append('\n');
            report.append("calls=").append(String.join(",", calls)).append('\n');
            report.append("activeId=").append(registry.activeWorkspace()
                    .map(LocalWorkspace::id).orElse("")).append('\n');
            report.append("storageDir=").append(storageDir).append('\n');
            report.append("contextNull=").append(WorkspaceContext.current() == null).append('\n');
            report.append("targetUserVersion=").append(
                    WorkspaceVerification.userVersion(target.databaseFile())).append('\n');
            report.append("oldUserVersion=").append(
                    WorkspaceVerification.userVersion(active.databaseFile())).append('\n');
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
        }
    }
}
