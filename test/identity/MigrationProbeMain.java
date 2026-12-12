package identity;

import application.identity.WorkspaceBootstrap;
import util.StoragePaths;

import java.nio.file.Path;

/**
 * 迁移故障注入子进程：在独立 JVM 中执行 WorkspaceBootstrap.prepare（含旧库迁移）。
 *
 * <p>配合 {@code -Dfa.migration.pauseAfter=db-copied|files-started|files-done} 与
 * {@code -Dfa.migration.marker=<file>} 使用：测试等在 marker 出现后强杀本进程，模拟断电/杀进程。</p>
 */
public final class MigrationProbeMain {

    private MigrationProbeMain() {
    }

    public static void main(String[] args) {
        if (args.length < 1) {
            System.err.println("usage: MigrationProbeMain <rootDir>");
            System.exit(2);
        }
        Path root = Path.of(args[0]).toAbsolutePath().normalize();
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, root.toString());
        StoragePaths.resetForTesting();
        try {
            WorkspaceBootstrap.Result result = WorkspaceBootstrap.prepare(root);
            System.out.println("MIGRATED=" + result.migrated());
            System.out.println("LEGACY_FALLBACK=" + result.legacyFallback());
            System.out.println("ACTIVE=" + (result.activeWorkspace() == null ? ""
                    : result.activeWorkspace().id()));
            System.out.println("STATE=" + (result.activeWorkspace() == null ? ""
                    : result.activeWorkspace().state()));
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(3);
        }
        System.exit(0);
    }
}
