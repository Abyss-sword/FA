package api;

import java.time.Instant;
import java.util.Set;

/**
 * 已配对设备（不包含令牌明文，只保留 SHA-256 指纹）。
 *
 * <p>3.4-A 起设备绑定到创建它的本地工作区：{@code workspaceId/workspaceName} 可空，
 * 兼容 3.3 及更早的 devices.json（无这两个字段，视为“未绑定”）。只有真正创建过令牌的
 * 工作区才能校验该令牌，避免复制/恢复 devices.json 后跨工作区读取数据。</p>
 */
public record ApiDevice(String id, String name, Set<String> scopes, Instant createdAt,
                        Instant lastUsedAt, Instant expiresAt, boolean revoked,
                        String workspaceId, String workspaceName) {

    public ApiDevice {
        scopes = scopes == null ? Set.of() : Set.copyOf(scopes);
        workspaceId = normalize(workspaceId);
        workspaceName = normalize(workspaceName);
    }

    /** 兼容旧构造器：3.3 之前的设备记录没有工作区绑定。 */
    public ApiDevice(String id, String name, Set<String> scopes, Instant createdAt,
                     Instant lastUsedAt, Instant expiresAt, boolean revoked) {
        this(id, name, scopes, createdAt, lastUsedAt, expiresAt, revoked, null, null);
    }

    public boolean active(Instant now) {
        return !revoked && now.isBefore(expiresAt);
    }

    public boolean hasScope(String scope) {
        return scopes.contains(scope);
    }

    /** 是否已绑定工作区；false 表示旧记录，等待首次成功校验后迁移。 */
    public boolean boundToWorkspace() {
        return workspaceId != null;
    }

    private static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
