package application.identity;

import java.nio.file.Path;

/**
 * 当前运行期的工作区上下文（只读快照）。
 *
 * <p>业务层不要直接使用“默认档案 ID”推断账号；所有业务数据访问都发生在某个已激活的
 * {@link LocalWorkspace} 目录内。上下文只在启动/安全重启时设置，切换工作区后旧上下文立即失效。</p>
 */
public record WorkspaceContext(LocalWorkspace workspace, AccountIdentity account, Path rootDir,
                               String runtimeMode) {

    public static final String MODE_LOCAL = "LOCAL";
    public static final String MODE_LOCAL_ACCOUNT = "LOCAL_ACCOUNT";
    public static final String MODE_LEGACY = "LEGACY_COMPAT";

    private static volatile WorkspaceContext current;

    /** 当前上下文；尚未进入任何工作区时返回 null。 */
    public static WorkspaceContext current() {
        return current;
    }

    public static void setCurrent(WorkspaceContext context) {
        current = context;
    }

    /** 安全重启/退出：清除旧上下文，防止切换后误用旧工作区。 */
    public static void clear() {
        current = null;
    }

    /** 仅测试：清除旧上下文（等价于 {@link #clear()}）。 */
    public static void clearForTesting() {
        clear();
    }

    public String workspaceId() {
        return workspace == null ? null : workspace.id();
    }
}