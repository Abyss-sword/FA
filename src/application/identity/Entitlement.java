package application.identity;

/** 功能授权：本地核心功能默认可用；云同步/云备份在未接入真实云端前保持不可用。 */
public record Entitlement(String id, String workspaceId, String accountId, String feature,
                          String status, String source, String grantedAt, String expiresAt) {

    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_DISABLED = "DISABLED";

    public static final String FEATURE_LOCAL_CORE = "local_core";
    public static final String FEATURE_LOCAL_AGENT = "local_agent";
    public static final String FEATURE_CLOUD_SYNC = "cloud_sync";
    public static final String FEATURE_CLOUD_BACKUP = "cloud_backup";

    public boolean active() {
        return STATUS_ACTIVE.equalsIgnoreCase(status);
    }
}