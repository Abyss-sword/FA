package application.identity;

import storage.Database;

import java.nio.file.Files;

/**
 * 工作区切换（3.4-B A：真进程边界 / 安全重启）。
 *
 * <p>旧进程只做三件事：校验目标必须是 VERIFIED → 把“下次启动工作区”持久化到
 * {@code identity.db.active_workspace_id} → 依次停止后台任务/Agent/Pi、LAN API、checkpoint 关库、
 * 清空运行上下文并请求退出。旧进程<b>绝不</b>调用 {@code StoragePaths.activateWorkspace(target)}、
 * 也不初始化目标工作区业务库；目标目录与业务库只由新进程的启动编排在重新校验 VERIFIED 后激活。</p>
 *
 * <p>切换过程中任一步失败会回滚 active 指针与旧上下文，旧进程继续使用原工作区目录（StoragePaths 从未改变）。</p>
 */
public final class WorkspaceSwitchService {

    /** 运行时端口：由 MainApp/UI 注入，测试可替换为无 UI 实现。 */
    public interface Ports {
        void persistDraftsAndStopBackgroundTasks();

        void closeLanApi();

        void clearCaches();

        void requestProcessRestart(LocalWorkspace target);
    }

    public record Outcome(boolean accepted, LocalWorkspace target, String message) {
    }

    /** 只校验目标是否可切换；不改变任何状态。 */
    public static String validate(WorkspaceRegistry registry, LocalWorkspace target) {
        if (registry == null || target == null) {
            return "工作区不存在";
        }
        LocalWorkspace stored = registry.findWorkspace(target.id()).orElse(null);
        if (stored == null) {
            return "工作区未登记：" + target.id();
        }
        if (stored.archived()) {
            return "归档工作区不能切换：" + stored.displayName();
        }
        if (!stored.verified()) {
            return "工作区尚未通过校验（state=" + stored.state() + "），不能切换："
                    + stored.displayName();
        }
        if (!Files.isDirectory(stored.directory())) {
            return "工作区目录不存在：" + stored.directory();
        }
        WorkspaceVerification.Result verification = WorkspaceVerification
                .verifyForActivation(registry.rootDir(), stored.directory());
        if (!verification.ok()) {
            return "工作区业务库校验失败：" + verification.reason();
        }
        return null;
    }

    /**
     * 执行切换：只持久化“下次启动工作区”并停止旧进程中的运行时资源，不激活目标目录。
     *
     * <p>成功返回 accepted=true，随后由上层退出/重启进程；新进程启动时会重新校验并激活目标。</p>
     */
    public static synchronized Outcome switchTo(WorkspaceRegistry registry, LocalWorkspace target,
                                                Ports ports) {
        String invalid = validate(registry, target);
        if (invalid != null) {
            return new Outcome(false, null, invalid);
        }
        if (ports == null) {
            throw new IllegalArgumentException("切换端口不能为 null");
        }
        LocalWorkspace stored = registry.findWorkspace(target.id()).orElseThrow();
        LocalWorkspace previous = registry.activeWorkspace().orElse(null);
        WorkspaceContext previousContext = WorkspaceContext.current();
        String previousWorkspaceId = previous == null ? null : previous.id();
        try {
            // 1) 只持久化“下次启动工作区”（identity.db），旧进程业务目录保持不变。
            registry.setActiveWorkspace(stored.id());
            // 2) 依次停止可能写数据的运行时资源。
            ports.persistDraftsAndStopBackgroundTasks();
            ports.closeLanApi();
            // 3) checkpoint 并关闭当前业务库；不做任何目标目录激活/初始化。
            Database.closeForWorkspaceSwitch();
            // 4) 清空旧上下文，避免退出前还有代码按旧工作区写数据。
            WorkspaceContext.clear();
            ports.clearCaches();
            // 5) 请求上层退出/重启；新进程会重新获取单实例锁并加载目标。
            ports.requestProcessRestart(stored);
            registry.logEvent("WORKSPACE_SWITCH_REQUESTED", null, stored.id(),
                    previousWorkspaceId == null ? "" : previousWorkspaceId);
            return new Outcome(true, stored,
                    "已选择下次启动工作区 \"" + stored.displayName()
                            + "\"（旧进程不会激活目标目录），应用将退出；重启后才会加载该工作区");
        } catch (RuntimeException failure) {
            // 回滚：恢复 active 指针与旧上下文；StoragePaths 从未改变，旧进程可继续使用原目录。
            if (previousWorkspaceId != null) {
                try {
                    registry.setActiveWorkspace(previousWorkspaceId);
                } catch (RuntimeException ignored) {
                    // 恢复失败时保留原选择，由启动校验兜底
                }
            } else {
                try {
                    registry.clearActiveWorkspace();
                } catch (RuntimeException ignored) {
                    // 同上
                }
            }
            if (previous != null && Files.isDirectory(previous.directory())) {
                try {
                    WorkspaceContext restored = previousContext != null
                            && previousContext.workspace() != null
                            && previous.id().equals(previousContext.workspace().id())
                            ? new WorkspaceContext(previous, previousContext.account(),
                            previousContext.rootDir(), previousContext.runtimeMode())
                            : new WorkspaceContext(previous, null, registry.rootDir(),
                            WorkspaceContext.MODE_LOCAL);
                    WorkspaceContext.setCurrent(restored);
                } catch (RuntimeException ignored) {
                    // 目录不可用时保持上下文为空，避免误写
                }
            } else {
                WorkspaceContext.clear();
            }
            return new Outcome(false, null, "切换工作区失败，已保持原工作区："
                    + (failure.getMessage() == null ? failure.getClass().getSimpleName()
                    : failure.getMessage()));
        }
    }

    /** 无 UI/测试用端口：只记录调用，不真正退出进程。 */
    public static final class NoopPorts implements Ports {
        public boolean draftsHandled;
        public boolean apiClosed;
        public boolean cachesCleared;
        public boolean restartRequested;

        @Override
        public void persistDraftsAndStopBackgroundTasks() {
            draftsHandled = true;
        }

        @Override
        public void closeLanApi() {
            apiClosed = true;
        }

        @Override
        public void clearCaches() {
            cachesCleared = true;
        }

        @Override
        public void requestProcessRestart(LocalWorkspace target) {
            restartRequested = true;
        }
    }
}
