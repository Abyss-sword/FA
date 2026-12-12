package application.cloud.credentials;

import application.cloud.CloudTokens;

/**
 * shutdown hook 子进程探针：创建真实 DPAPI worker，打印其 PID 后正常退出；
 * 父测试随后验证 PowerShell 子进程已被 shutdown hook / stdin EOF 关闭。
 *
 * <p>仅测试使用；不写任何真实用户目录（令牌目录由参数注入临时目录）。</p>
 */
public final class WorkerShutdownProbe {

    private WorkerShutdownProbe() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1 || args[0].isBlank()) {
            System.err.println("usage: WorkerShutdownProbe <token-dir>");
            System.exit(2);
        }
        System.setProperty(WindowsDpapiCloudTokenStore.TOKEN_DIR_PROPERTY, args[0]);
        WindowsDpapiCloudTokenStore store = new WindowsDpapiCloudTokenStore();
        try {
            CloudTokens tokens = new CloudTokens(
                    "shutdown-probe-access", "shutdown-probe-refresh", "shutdown-probe-id",
                    "Bearer", 1L, "openid");
            store.save("shutdown-hook-account", tokens);
            long workerPid = store.dpapiForTesting().workerPidForTesting();
            System.out.println("WORKER_PID=" + workerPid);
            System.out.flush();
            if (workerPid <= 0L) {
                System.exit(3);
            }
        } finally {
            // 正常退出路径：不显式 close，让 JVM shutdown hook 负责关闭 worker。
            System.exit(0);
        }
    }
}
