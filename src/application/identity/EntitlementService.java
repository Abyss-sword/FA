package application.identity;

import java.util.ArrayList;
import java.util.List;

/**
 * 功能授权：本地核心能力始终可用；云同步/云备份在没有真实云账号与授权前保持不可用。
 *
 * <p>授权记录写身份库，按工作区隔离；不允许通过工作区外的行级 profile 标记推断账号权益。</p>
 */
public final class EntitlementService {

    private final WorkspaceRegistry registry;

    public EntitlementService(WorkspaceRegistry registry) {
        if (registry == null) {
            throw new IllegalArgumentException("WorkspaceRegistry 不能为 null");
        }
        this.registry = registry;
    }

    /** 幂等写入本地默认授权：本地核心/本地 Agent 可用，云同步/云备份不可用。 */
    public List<Entitlement> ensureLocalDefaults(LocalWorkspace workspace, AccountIdentity account) {
        if (workspace == null) {
            throw new IllegalArgumentException("工作区不能为空");
        }
        registry.grantEntitlement(workspace.id(), account == null ? null : account.id(),
                Entitlement.FEATURE_LOCAL_CORE, Entitlement.STATUS_ACTIVE, "LOCAL_DEFAULT");
        registry.grantEntitlement(workspace.id(), account == null ? null : account.id(),
                Entitlement.FEATURE_LOCAL_AGENT, Entitlement.STATUS_ACTIVE, "LOCAL_DEFAULT");
        registry.grantEntitlement(workspace.id(), account == null ? null : account.id(),
                Entitlement.FEATURE_CLOUD_SYNC, Entitlement.STATUS_DISABLED, "NOT_CONNECTED");
        registry.grantEntitlement(workspace.id(), account == null ? null : account.id(),
                Entitlement.FEATURE_CLOUD_BACKUP, Entitlement.STATUS_DISABLED, "NOT_CONNECTED");
        return list(workspace.id());
    }

    public List<Entitlement> list(String workspaceId) {
        return registry.listEntitlements(workspaceId);
    }

    public boolean hasFeature(String workspaceId, String feature) {
        for (Entitlement entitlement : list(workspaceId)) {
            if (entitlement.feature().equals(feature)) {
                return entitlement.active();
            }
        }
        return false;
    }

    /** 本阶段云功能不可用；只有真实 OIDC 账号 + 云端授权行才允许为 true。 */
    public boolean cloudAvailable(LocalWorkspace workspace, AccountIdentity account) {
        if (workspace == null || account == null || !account.cloud()) {
            return false;
        }
        List<String> cloudFeatures = new ArrayList<>();
        cloudFeatures.add(Entitlement.FEATURE_CLOUD_SYNC);
        for (Entitlement entitlement : list(workspace.id())) {
            if (cloudFeatures.contains(entitlement.feature()) && entitlement.active()
                    && !"NOT_CONNECTED".equalsIgnoreCase(entitlement.source())) {
                return true;
            }
        }
        return false;
    }
}