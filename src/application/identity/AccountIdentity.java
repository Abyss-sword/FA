package application.identity;

/**
 * 账号身份：LOCAL 为本机离线账号（不需要云端），CLOUD 为未来 OIDC 账号。
 *
 * <p>账号不持有业务数据；业务数据归工作区。一个账号可以显式绑定一个或多个本地工作区，
 * 绑定不会上传任何训练/身体/照片/Agent 记忆数据。</p>
 */
public record AccountIdentity(String id, String kind, String displayName, String email,
                              String status, String createdAt, String updatedAt,
                              String lastLoginAt, String externalSubject, String issuer) {

    public static final String KIND_LOCAL = "LOCAL";
    public static final String KIND_CLOUD = "CLOUD";
    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_DISABLED = "DISABLED";

    public boolean local() {
        return KIND_LOCAL.equalsIgnoreCase(kind);
    }

    public boolean cloud() {
        return KIND_CLOUD.equalsIgnoreCase(kind);
    }
}