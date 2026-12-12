package application.backup.crypto;

import java.time.Instant;
import java.util.Arrays;

/**
 * 工作区备份密钥束：工作区主密钥（WMK）+ 备份数据密钥（DEK）。
 *
 * <p>不可变对象；构造时复制入参，访问时通过 {@link #copyWmk()}/{@link #copyDek()} 返回副本，
 * 避免调用方无意中共享同一个可清零数组。{@link #destroy()} 会原地清零内部密钥，
 * 之后访问得到全零副本；本对象不提供任何日志/字符串输出密钥的路径。</p>
 *
 * <p>密钥语义：WMK 长期代表工作区，轮换时保持不变；DEK 每次 {@code rotate()} 更新，
 * 旧 DEK 保留用于解密旧备份。两者均为 32 字节（AES-256）。</p>
 */
public final class BackupKeyBundle {

    /** 密钥长度（字节）。 */
    public static final int KEY_BYTES = 32;

    private final String workspaceId;
    private final int keyVersion;
    private final byte[] workspaceMasterKey;
    private final byte[] backupDek;
    private final Instant createdAt;

    public BackupKeyBundle(String workspaceId, int keyVersion, byte[] workspaceMasterKey,
            byte[] backupDek, Instant createdAt) {
        CryptoSupport.requireWorkspaceId(workspaceId);
        if (keyVersion < 1) {
            throw new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT,
                    "密钥版本不合法");
        }
        if (workspaceMasterKey == null || workspaceMasterKey.length != KEY_BYTES) {
            throw new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT,
                    "工作区主密钥长度必须为 32 字节");
        }
        if (backupDek == null || backupDek.length != KEY_BYTES) {
            throw new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT,
                    "备份数据密钥长度必须为 32 字节");
        }
        if (createdAt == null) {
            throw new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT,
                    "创建时间为空");
        }
        this.workspaceId = workspaceId;
        this.keyVersion = keyVersion;
        this.workspaceMasterKey = Arrays.copyOf(workspaceMasterKey, KEY_BYTES);
        this.backupDek = Arrays.copyOf(backupDek, KEY_BYTES);
        this.createdAt = createdAt;
    }

    public String workspaceId() {
        return workspaceId;
    }

    public int keyVersion() {
        return keyVersion;
    }

    public Instant createdAt() {
        return createdAt;
    }

    /** 返回工作区主密钥副本；调用方负责用后清零。 */
    public byte[] copyWmk() {
        return Arrays.copyOf(workspaceMasterKey, KEY_BYTES);
    }

    /** 返回备份数据密钥副本；调用方负责用后清零。 */
    public byte[] copyDek() {
        return Arrays.copyOf(backupDek, KEY_BYTES);
    }

    /** 原地清零内部密钥（幂等）；之后 {@link #copyWmk()}/{@link #copyDek()} 返回全零副本。 */
    public void destroy() {
        Arrays.fill(workspaceMasterKey, (byte) 0);
        Arrays.fill(backupDek, (byte) 0);
    }

    @Override
    public String toString() {
        return "BackupKeyBundle[workspaceId=" + workspaceId
                + ", keyVersion=" + keyVersion
                + ", createdAt=" + createdAt
                + ", keys=<redacted>]";
    }
}
