package application.identity;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 本地工作区：业务数据的物理隔离边界。
 *
 * <p>每个工作区有自己的业务 SQLite 数据库、照片、备份、Agent 记忆、草稿与缓存目录；
 * 账号隔离不依赖业务表里的 {@code profile_id}。工作区可以被账号显式绑定，但绑定不会上传数据。</p>
 *
 * <p>3.4-B A 起工作区有明确生命周期（写入 identity.db 的 {@code workspace.state}）：</p>
 * <ul>
 *   <li>{@link #STATE_PROVISIONING}：新建但尚未完成首次初始化，不得激活；</li>
 *   <li>{@link #STATE_MIGRATING}：旧数据迁移进行中，不得激活；</li>
 *   <li>{@link #STATE_VERIFIED}：业务库完整性校验通过，只有该状态可被激活/设为 active；</li>
 *   <li>{@link #STATE_FAILED}：创建/迁移/校验失败，保留目录供排障，不得激活；</li>
 *   <li>{@link #STATE_ARCHIVED}：仅由用户归档，不得激活。</li>
 * </ul>
 */
public record LocalWorkspace(String id, String displayName, Path directory, String state,
                             String createdAt, String lastOpenedAt, int businessSchemaVersion,
                             String createdByAccountId) {

    public static final String STATE_PROVISIONING = "PROVISIONING";
    public static final String STATE_MIGRATING = "MIGRATING";
    public static final String STATE_VERIFIED = "VERIFIED";
    public static final String STATE_FAILED = "FAILED";
    public static final String STATE_ARCHIVED = "ARCHIVED";

    /**
     * 3.4-A 旧状态 ACTIVE：只用于升级兼容。启动 reconcile 会重新校验业务库后把它迁移为
     * {@link #STATE_VERIFIED} 或 FAILED，绝不再写回该值。
     */
    public static final String STATE_LEGACY_ACTIVE = "ACTIVE";

    /**
     * @deprecated 3.4-B A：ACTIVE 语义已由 {@link #STATE_VERIFIED} 取代；保留常量仅为兼容旧调用。
     */
    @Deprecated
    public static final String STATE_ACTIVE = STATE_VERIFIED;

    /** 是否可被激活/设为当前工作区（只有 VERIFIED 可以）。 */
    public boolean verified() {
        return STATE_VERIFIED.equalsIgnoreCase(state);
    }

    /** 与 {@link #verified()} 等价，保留 3.4-A 的调用点语义。 */
    public boolean active() {
        return verified();
    }

    public boolean provisioning() {
        return STATE_PROVISIONING.equalsIgnoreCase(state);
    }

    public boolean migrating() {
        return STATE_MIGRATING.equalsIgnoreCase(state);
    }

    public boolean failed() {
        return STATE_FAILED.equalsIgnoreCase(state);
    }

    public boolean archived() {
        return STATE_ARCHIVED.equalsIgnoreCase(state);
    }

    /** 是否为 3.4-A 遗留的 ACTIVE 状态（升级时需转 VERIFIED/FAILED）。 */
    public boolean legacyActiveState() {
        return STATE_LEGACY_ACTIVE.equalsIgnoreCase(state);
    }

    public Path databaseFile() {
        return directory.resolve(WorkspaceVerification.DB_FILE_NAME);
    }

    public boolean databaseExists() {
        return Files.isRegularFile(databaseFile());
    }
}
