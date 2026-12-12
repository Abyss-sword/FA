package application.identity;

/** 设备身份：本机设备登记（未来云账号的多设备同步入口）；始终绑定一个工作区。 */
public record DeviceIdentity(String id, String accountId, String workspaceId, String name,
                             String platform, String createdAt, String lastSeenAt, boolean revoked) {

    public boolean active() {
        return !revoked;
    }
}