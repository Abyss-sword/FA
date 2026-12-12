package identity;

import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import util.StoragePaths;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 数据目录回退子进程：父进程把本进程工作目录设为 fallbackDir，并传入一个不可用的首选目录。
 *
 * <p>验证 StoragePaths 回退到 CWD 后，身份库与 workspaces 都建立在回退根下，不引用其他根绝对路径。</p>
 */
public final class FallbackProbeMain {

    private FallbackProbeMain() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: FallbackProbeMain <unusablePreferred> <reportFile>");
            System.exit(2);
        }
        Path unusablePreferred = Path.of(args[0]).toAbsolutePath().normalize();
        Path reportFile = Path.of(args[1]).toAbsolutePath().normalize();
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, unusablePreferred.toString());
        StoragePaths.resetForTesting();
        Path root = StoragePaths.initialize();
        WorkspaceBootstrap.Result boot = WorkspaceBootstrap.prepare(root);
        LocalWorkspace workspace = WorkspaceBootstrap.createDefaultWorkspace(
                boot.registry(), null, "回退工作区");
        String report = "root=" + root.toAbsolutePath().normalize() + "\n"
                + "userDir=" + Path.of("").toAbsolutePath().normalize() + "\n"
                + "cwdFallback=" + root.toAbsolutePath().normalize()
                        .equals(Path.of("").toAbsolutePath().normalize()) + "\n"
                + "identityExists=" + Files.isRegularFile(root.resolve("identity.db")) + "\n"
                + "workspacesExists=" + Files.isDirectory(root.resolve("workspaces")) + "\n"
                + "workspaceDir=" + workspace.directory().toAbsolutePath().normalize() + "\n"
                + "workspaceUnderRoot=" + workspace.directory().toAbsolutePath().normalize()
                        .startsWith(root.toAbsolutePath().normalize().resolve("workspaces")) + "\n";
        Files.writeString(reportFile, report, StandardCharsets.UTF_8);
        System.out.println(report);
        System.exit(0);
    }
}
