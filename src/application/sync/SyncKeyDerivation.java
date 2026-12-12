package application.sync;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 同步用途密钥派生：{@code HKDF-SHA256(ikm=WMK, salt=UTF8("FA-SYNC-KDF/1"),
 * info=UTF8("workspaceId=<id>;keyVersion=<n>"), L=32)}。
 *
 * <p>严格按 RFC 5869 实现（extract + expand）；同步密钥不落盘，调用方负责用后
 * {@link #wipe(byte[])}。备份 DEK 不参与同步，同步密钥也不用于备份容器。</p>
 */
public final class SyncKeyDerivation {

    public static final int SYNC_KEY_BYTES = 32;
    public static final String SALT_TEXT = "FA-SYNC-KDF/1";

    private static final byte[] SALT = SALT_TEXT.getBytes(StandardCharsets.UTF_8);

    private SyncKeyDerivation() {
    }

    /**
     * 从工作区主密钥派生同步密钥。
     *
     * @param workspaceMasterKey 32 字节 WMK（不修改入参）
     * @param workspaceId        云端工作区 UUID（AAD/密钥信封使用同一值）
     * @param keyVersion         WMK 当前版本，必须 &gt;= 1
     * @return 32 字节同步密钥副本；调用方负责清零
     */
    public static byte[] derive(byte[] workspaceMasterKey, String workspaceId, int keyVersion) {
        if (workspaceMasterKey == null || workspaceMasterKey.length != 32) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT,
                    "工作区主密钥长度必须为 32 字节");
        }
        if (workspaceId == null || workspaceId.isBlank()) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "工作区标识不能为空");
        }
        if (keyVersion < 1) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "密钥版本必须 >= 1");
        }
        byte[] info = infoFor(workspaceId, keyVersion);
        try {
            return hkdfSha256(workspaceMasterKey, SALT, info, SYNC_KEY_BYTES);
        } finally {
            wipe(info);
        }
    }

    static byte[] infoFor(String workspaceId, int keyVersion) {
        return ("workspaceId=" + workspaceId + ";keyVersion=" + keyVersion)
                .getBytes(StandardCharsets.UTF_8);
    }

    /** RFC 5869 HKDF-SHA256；本类只用于固定 32 字节输出，但实现支持任意 L。 */
    static byte[] hkdfSha256(byte[] ikm, byte[] salt, byte[] info, int length) {
        if (ikm == null || ikm.length == 0 || length < 1) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "HKDF 参数无效");
        }
        byte[] effectiveSalt = salt == null || salt.length == 0 ? new byte[32] : salt;
        byte[] prk = null;
        byte[] previous = new byte[0];
        byte[] output = new byte[length];
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(effectiveSalt, "HmacSHA256"));
            prk = mac.doFinal(ikm);
            mac.init(new SecretKeySpec(prk, "HmacSHA256"));
            int offset = 0;
            int counter = 1;
            while (offset < length) {
                mac.update(previous);
                if (info != null && info.length > 0) {
                    mac.update(info);
                }
                mac.update((byte) counter);
                byte[] block = mac.doFinal();
                wipe(previous);
                previous = block;
                int take = Math.min(block.length, length - offset);
                System.arraycopy(block, 0, output, offset, take);
                offset += take;
                counter++;
                if (counter > 255) {
                    throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "HKDF 输出过长");
                }
            }
            return output;
        } catch (GeneralSecurityException e) {
            wipe(output);
            throw new SyncException(SyncException.Code.CRYPTO_FAILURE, "HKDF 密钥派生失败", e);
        } finally {
            wipe(prk);
            wipe(previous);
            if (salt == effectiveSalt) {
                // 调用方传入的 salt 所有权不变
            } else {
                wipe(effectiveSalt);
            }
        }
    }

    /** 安全清零；null 安全。 */
    public static void wipe(byte[] bytes) {
        if (bytes != null) {
            Arrays.fill(bytes, (byte) 0);
        }
    }
}
