package application.sync;

import application.backup.crypto.LocalKeyProtector;
import application.cloud.session.CloudAccountCoordinator;
import application.identity.LocalWorkspace;
import java.nio.file.Path;
import java.time.Clock;
import util.AppLog;

/**
 * 桌面同步运行时：应用级装配点，UI 与自动调度共用一个 {@link CloudSyncService}。
 *
 * <p>服务创建是惰性的（{@link #service()}），因为读取云端工作区绑定可能触发一次网络/令牌
 * 刷新；因此 UI 只在后台线程调用，自动调度线程天然不在 JavaFX 线程。未配置云账号或未选择
 * 工作区时 {@link #service()} 抛带码的 {@link SyncException}，UI 显示“同步未开放/未配置”，
 * 不影响本地业务。</p>
 */
public final class SyncRuntime implements AutoCloseable {

    private static SyncRuntime current;

    private final Path dataRoot;
    private final LocalWorkspace workspace;
    private final CloudAccountCoordinator coordinator;
    private final LocalKeyProtector protector;
    private final Runnable sessionsImported;
    private final SyncAutoScheduler scheduler;

    private CloudSyncService service;
    private String serviceErrorCode = "";

    private SyncRuntime(Path dataRoot, LocalWorkspace workspace,
                        CloudAccountCoordinator coordinator, LocalKeyProtector protector,
                        Runnable sessionsImported, long intervalMs) {
        this.dataRoot = dataRoot;
        this.workspace = workspace;
        this.coordinator = coordinator;
        this.protector = protector;
        this.sessionsImported = sessionsImported == null ? () -> { } : sessionsImported;
        this.scheduler = new SyncAutoScheduler(this::autoSyncOnce, intervalMs);
    }

    /**
     * 应用启动时装配：workspace 为空或云账号未配置时返回 null（本地模式不同步）。
     */
    public static synchronized SyncRuntime start(Path dataRoot, LocalWorkspace workspace,
            CloudAccountCoordinator coordinator, LocalKeyProtector protector,
            Runnable sessionsImported) {
        if (dataRoot == null || workspace == null) {
            return null;
        }
        SyncRuntime runtime = new SyncRuntime(dataRoot, workspace, coordinator, protector,
                sessionsImported, SyncAutoScheduler.DEFAULT_INTERVAL_MS);
        current = runtime;
        AppLog.info("云同步运行时已装配：workspace=" + workspace.id()
                + " cloudConfigured=" + (coordinator != null && coordinator.isConfigured()));
        return runtime;
    }

    public static synchronized SyncRuntime current() {
        return current;
    }

    /** 停止调度与服务；可重复调用。 */
    public static synchronized void stop() {
        SyncRuntime runtime = current;
        current = null;
        if (runtime != null) {
            runtime.close();
        }
    }

    public SyncAutoScheduler scheduler() {
        return scheduler;
    }

    public LocalWorkspace workspace() {
        return workspace;
    }

    /** 惰性创建并缓存服务；失败原因保留为 {@link #serviceErrorCode()}。 */
    public synchronized CloudSyncService service() {
        if (service != null) {
            return service;
        }
        try {
            service = CloudSyncService.create(dataRoot, workspace, coordinator, protector,
                    Clock.systemUTC(), sessionsImported);
            serviceErrorCode = "";
            return service;
        } catch (SyncException e) {
            serviceErrorCode = e.code().name();
            throw e;
        }
    }

    /** 最近一次创建失败的错误码；无失败为空串。 */
    public synchronized String serviceErrorCode() {
        return serviceErrorCode;
    }

    /** 自动同步一轮：未启用时不访问网络（契约 §7 默认关闭）。 */
    private void autoSyncOnce() {
        CloudSyncService sync;
        try {
            sync = service();
        } catch (SyncException notConfigured) {
            return;
        }
        CloudSyncService.SyncStatus status = sync.status();
        if (!status.enabled()) {
            return;
        }
        sync.syncNow();
    }

    @Override
    public void close() {
        scheduler.close();
        synchronized (this) {
            service = null;
        }
    }
}
