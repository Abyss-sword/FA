package api;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * 桌面进程内 API 生命周期：默认关闭；显式启动/停止，退出时关闭；只保留一个实例。
 *
 * <p>3.4-A 工作区隔离：启动时把 {@code WorkspaceContext.current()} 的工作区 id/名称绑定到
 * {@link ApiConfig} 与设备令牌存储，配对状态/QR 可展示 workspaceId/workspaceName；
 * 上下文为空（测试/headless/legacy 兼容）时保持旧行为。切换工作区必须先
 * {@link #stop()}，不允许同一个运行实例跨工作区继续服务。</p>
 */
public final class ApiServerManager {

    private static ApiServer server;
    private static boolean shutdownHookInstalled;

    private ApiServerManager() {
    }

    public static synchronized boolean running() {
        return server != null;
    }

    public static synchronized int port() {
        return server == null ? -1 : server.port();
    }

    public static synchronized ApiServer server() {
        return server;
    }

    /** 按环境配置启动（证书缺失/错误时抛 IOException，不降级 HTTP）。 */
    public static synchronized ApiServer start(Path dataDir) throws IOException {
        if (server != null) {
            return server;
        }
        return start(ApiConfig.fromEnvironment(dataDir));
    }

    public static synchronized ApiServer start(ApiConfig config) throws IOException {
        if (server != null) {
            return server;
        }
        // 启动即绑定当前工作区；ApiServer 内部再次幂等绑定，直接调用 ApiServer.start 的测试同样生效。
        server = ApiServer.start(config.bindCurrentWorkspace());
        if (!shutdownHookInstalled) {
            shutdownHookInstalled = true;
            Runtime.getRuntime().addShutdownHook(new Thread(ApiServerManager::stop, "fitness-api-stop"));
        }
        return server;
    }

    public static synchronized void stop() {
        ApiServer current = server;
        server = null;
        if (current != null) {
            current.close();
        }
    }

    /** 当前 API 实例绑定的工作区 id；未运行/未绑定返回 null。 */
    public static synchronized String workspaceId() {
        return server == null ? null : server.workspaceId();
    }

    /** 当前 API 实例绑定的工作区名称；未运行/未绑定返回 null。 */
    public static synchronized String workspaceName() {
        return server == null ? null : server.workspaceName();
    }

    /** 配对状态（含 workspaceId/workspaceName）；未运行返回 null。 */
    public static synchronized ApiPairingService.PairingCode startPairingStatus() {
        return server == null ? null : server.pairing().start();
    }

    public static synchronized String startPairing() {
        ApiPairingService.PairingCode status = startPairingStatus();
        return status == null ? null : status.code();
    }

    public static synchronized List<ApiDevice> devices() {
        return server == null ? List.of() : server.devices().list();
    }

    public static synchronized int revokeAll() {
        return server == null ? 0 : server.devices().revokeAll();
    }

    public static synchronized boolean revoke(String deviceId) {
        return server != null && server.devices().revoke(deviceId);
    }
}
