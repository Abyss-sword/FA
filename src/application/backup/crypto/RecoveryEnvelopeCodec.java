package application.backup.crypto;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 恢复信封编解码：恢复凭据 → PBKDF2-HMAC-SHA256 KEK → AES-256-GCM 包裹备份密钥束。
 *
 * <p>安全边界：</p>
 * <ul>
 *   <li>salt 16 字节、nonce 12 字节都由 SecureRandom 每次重新生成；同一密钥束多次 wrap 的
 *       salt/nonce/密文都不同，不存在 nonce 复用。</li>
 *   <li>AAD 绑定工作区、密钥版本、信封 ID、KDF 名、迭代次数和 salt；任何元数据被篡改都会
 *       在解密前被 AAD 校验拒绝。</li>
 *   <li>错误恢复凭据只会在 GCM tag 校验时失败，统一映射为 WRONG_RECOVERY_CREDENTIAL；
 *       错误信息不区分“凭据错误”和“密文损坏”，避免给离线爆破提供额外信号。</li>
 *   <li>明文/KEK/密钥副本全部在 finally 中清零；本类不写日志、不打印任何密钥材料。</li>
 * </ul>
 */
public final class RecoveryEnvelopeCodec {

    public static final int PBKDF2_ITERATIONS = 210_000;
    public static final int SALT_BYTES = 16;
    public static final int IV_BYTES = 12;
    public static final int TAG_BITS = 128;

    private static final int KEK_BYTES = 32;
    private static final String PLAINTEXT_FORMAT = "FA-BACKUP-KEY-BUNDLE/1";
    private static final String AAD_VERSION = "FA-BACKUP-ENVELOPE/1";
    private static final Set<String> PLAINTEXT_FIELDS = Set.of("format", "workspaceId",
            "keyVersion", "workspaceMasterKey", "backupDek");

    public RecoveryEnvelopeCodec() {
    }

    /** 用恢复凭据包裹密钥束；返回的信封可安全持久化/上传。 */
    public static KeyEnvelope wrap(RecoveryCredential credential, BackupKeyBundle bundle,
            String label) {
        if (credential == null || bundle == null) {
            throw invalid("恢复凭据或密钥束为空");
        }
        String safeLabel = label == null ? "" : label;
        if (safeLabel.length() > 256) {
            throw invalid("信封标签过长");
        }
        byte[] workspaceMasterKey = bundle.copyWmk();
        byte[] backupDek = bundle.copyDek();
        byte[] secret = credential.secretBytes();
        byte[] salt = CryptoSupport.randomBytes(SALT_BYTES);
        byte[] nonce = CryptoSupport.randomBytes(IV_BYTES);
        byte[] plaintext = null;
        byte[] kek = null;
        byte[] aad = null;
        byte[] ciphertext = null;
        try {
            String envelopeId = UUID.randomUUID().toString();
            String saltBase64 = CryptoSupport.base64(salt);
            String aadText = aadText(bundle.workspaceId(), bundle.keyVersion(), envelopeId,
                    saltBase64);
            aad = aadText.getBytes(StandardCharsets.UTF_8);
            if (aad.length > KeyEnvelope.AAD_MAX_BYTES) {
                throw new BackupCryptoException(BackupCryptoException.Code.LIMIT_EXCEEDED,
                        "恢复信封 AAD 超过上限");
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("format", PLAINTEXT_FORMAT);
            payload.put("workspaceId", bundle.workspaceId());
            payload.put("keyVersion", bundle.keyVersion());
            payload.put("workspaceMasterKey",
                    Base64.getEncoder().encodeToString(workspaceMasterKey));
            payload.put("backupDek", Base64.getEncoder().encodeToString(backupDek));
            plaintext = CryptoJson.write(payload).getBytes(StandardCharsets.UTF_8);
            kek = pbkdf2(secret, salt, PBKDF2_ITERATIONS, KEK_BYTES);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(kek, "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad);
            ciphertext = cipher.doFinal(plaintext);
            if (ciphertext.length > KeyEnvelope.CIPHERTEXT_MAX_BYTES) {
                throw new BackupCryptoException(BackupCryptoException.Code.LIMIT_EXCEEDED,
                        "恢复信封密文超过上限");
            }
            return new KeyEnvelope(envelopeId, bundle.workspaceId(),
                    KeyEnvelope.TYPE_RECOVERY, bundle.keyVersion(),
                    KeyEnvelope.KDF_PBKDF2_HMAC_SHA256, PBKDF2_ITERATIONS, saltBase64,
                    KeyEnvelope.CIPHER_AES_256_GCM, CryptoSupport.base64(nonce),
                    CryptoSupport.base64(ciphertext), CryptoSupport.base64(aad), safeLabel,
                    Instant.now());
        } catch (GeneralSecurityException e) {
            throw new BackupCryptoException(BackupCryptoException.Code.KEY_STORE_UNAVAILABLE,
                    "恢复信封加密失败", e);
        } finally {
            CryptoSupport.wipe(workspaceMasterKey);
            CryptoSupport.wipe(backupDek);
            CryptoSupport.wipe(secret);
            CryptoSupport.wipe(salt);
            CryptoSupport.wipe(nonce);
            CryptoSupport.wipe(plaintext);
            CryptoSupport.wipe(kek);
            CryptoSupport.wipe(aad);
            CryptoSupport.wipe(ciphertext);
        }
    }

    /**
     * 用恢复凭据解出密钥束。
     *
     * @throws BackupCryptoException 信封结构/绑定不符（CORRUPT_CONTAINER）、密钥版本不符
     *         （WRONG_KEY）或恢复凭据错误（WRONG_RECOVERY_CREDENTIAL）
     */
    public static BackupKeyBundle unwrap(KeyEnvelope envelope, RecoveryCredential credential,
            String expectedWorkspaceId, int expectedKeyVersion) {
        if (envelope == null || credential == null) {
            throw invalid("恢复信封或恢复凭据为空");
        }
        if (!CryptoSupport.isValidWorkspaceId(expectedWorkspaceId) || expectedKeyVersion < 1) {
            throw invalid("期望工作区或密钥版本不合法");
        }
        if (!KeyEnvelope.TYPE_RECOVERY.equals(envelope.envelopeType())
                || !KeyEnvelope.KDF_PBKDF2_HMAC_SHA256.equals(envelope.kdf())
                || !KeyEnvelope.CIPHER_AES_256_GCM.equals(envelope.cipher())) {
            throw new BackupCryptoException(BackupCryptoException.Code.UNSUPPORTED_VERSION,
                    "恢复信封算法或类型不受支持");
        }
        if (!envelope.workspaceId().equals(expectedWorkspaceId)) {
            throw corrupt("恢复信封工作区不匹配");
        }
        if (envelope.keyVersion() != expectedKeyVersion) {
            throw new BackupCryptoException(BackupCryptoException.Code.WRONG_KEY,
                    "恢复信封密钥版本不匹配");
        }
        byte[] salt = null;
        byte[] nonce = null;
        byte[] ciphertext = null;
        byte[] storedAad = null;
        byte[] rebuiltAad = null;
        byte[] secret = null;
        byte[] kek = null;
        byte[] plaintext = null;
        try {
            salt = CryptoSupport.decodeBase64(envelope.saltBase64(),
                    BackupCryptoException.Code.CORRUPT_CONTAINER, "salt", 8,
                    KeyEnvelope.SALT_MAX_BYTES);
            nonce = CryptoSupport.decodeBase64(envelope.nonceBase64(),
                    BackupCryptoException.Code.CORRUPT_CONTAINER, "nonce",
                    KeyEnvelope.NONCE_BYTES, KeyEnvelope.NONCE_BYTES);
            ciphertext = CryptoSupport.decodeBase64(envelope.ciphertextBase64(),
                    BackupCryptoException.Code.CORRUPT_CONTAINER, "ciphertext", 1,
                    KeyEnvelope.CIPHERTEXT_MAX_BYTES);
            storedAad = CryptoSupport.decodeBase64(envelope.aadBase64(),
                    BackupCryptoException.Code.CORRUPT_CONTAINER, "aad", 1,
                    KeyEnvelope.AAD_MAX_BYTES);
            rebuiltAad = aadText(envelope.workspaceId(), envelope.keyVersion(),
                    envelope.envelopeId(), envelope.saltBase64())
                    .getBytes(StandardCharsets.UTF_8);
            if (!CryptoSupport.constantTimeEquals(storedAad, rebuiltAad)) {
                throw corrupt("恢复信封 AAD 校验失败");
            }
            secret = credential.secretBytes();
            kek = pbkdf2(secret, salt, envelope.iterations(), KEK_BYTES);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(kek, "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(storedAad);
            try {
                plaintext = cipher.doFinal(ciphertext);
            } catch (AEADBadTagException e) {
                throw new BackupCryptoException(
                        BackupCryptoException.Code.WRONG_RECOVERY_CREDENTIAL,
                        "恢复凭据错误或信封内容损坏");
            } catch (GeneralSecurityException e) {
                throw corrupt("恢复信封解密失败");
            }
            return parsePlaintext(plaintext, envelope, expectedWorkspaceId,
                    expectedKeyVersion);
        } catch (GeneralSecurityException e) {
            throw corrupt("恢复信封密钥派生失败");
        } finally {
            CryptoSupport.wipe(salt);
            CryptoSupport.wipe(nonce);
            CryptoSupport.wipe(ciphertext);
            CryptoSupport.wipe(storedAad);
            CryptoSupport.wipe(rebuiltAad);
            CryptoSupport.wipe(secret);
            CryptoSupport.wipe(kek);
            CryptoSupport.wipe(plaintext);
        }
    }

    private static BackupKeyBundle parsePlaintext(byte[] plaintext, KeyEnvelope envelope,
            String expectedWorkspaceId, int expectedKeyVersion) {
        Map<String, Object> payload = CryptoJson.parseObject(plaintext,
                KeyEnvelope.CIPHERTEXT_MAX_BYTES);
        CryptoJson.requireExactKeys(payload, PLAINTEXT_FIELDS);
        if (!PLAINTEXT_FORMAT.equals(CryptoJson.requireString(payload, "format"))) {
            throw corrupt("恢复信封明文格式不匹配");
        }
        if (!expectedWorkspaceId.equals(CryptoJson.requireString(payload, "workspaceId"))) {
            throw corrupt("恢复信封明文工作区不匹配");
        }
        int keyVersion = CryptoJson.requireInt(payload, "keyVersion", 1, Integer.MAX_VALUE);
        if (keyVersion != expectedKeyVersion || keyVersion != envelope.keyVersion()) {
            throw corrupt("恢复信封明文密钥版本不匹配");
        }
        byte[] workspaceMasterKey = CryptoSupport.decodeBase64(
                CryptoJson.requireString(payload, "workspaceMasterKey"),
                BackupCryptoException.Code.CORRUPT_CONTAINER, "workspaceMasterKey",
                BackupKeyBundle.KEY_BYTES, BackupKeyBundle.KEY_BYTES);
        byte[] backupDek = null;
        try {
            backupDek = CryptoSupport.decodeBase64(
                    CryptoJson.requireString(payload, "backupDek"),
                    BackupCryptoException.Code.CORRUPT_CONTAINER, "backupDek",
                    BackupKeyBundle.KEY_BYTES, BackupKeyBundle.KEY_BYTES);
            // 明文不携带 createdAt；恢复后的密钥束使用信封创建时间，仅作展示/审计用途。
            return new BackupKeyBundle(expectedWorkspaceId, keyVersion, workspaceMasterKey,
                    backupDek, envelope.createdAt());
        } finally {
            CryptoSupport.wipe(workspaceMasterKey);
            CryptoSupport.wipe(backupDek);
        }
    }

    private static String aadText(String workspaceId, int keyVersion, String envelopeId,
            String saltBase64) {
        return AAD_VERSION + "|" + workspaceId + "|" + keyVersion + "|" + envelopeId
                + "|" + KeyEnvelope.KDF_PBKDF2_HMAC_SHA256 + "|" + PBKDF2_ITERATIONS
                + "|" + saltBase64;
    }

    /** RFC 2898 PBKDF2-HMAC-SHA256，直接以 16 字节熵作为 password（跨语言可复现）。 */
    private static byte[] pbkdf2(byte[] password, byte[] salt, int iterations, int lengthBytes)
            throws GeneralSecurityException {
        if (password == null || salt == null || iterations < 1 || lengthBytes < 1) {
            throw new GeneralSecurityException("PBKDF2 参数无效");
        }
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(password, "HmacSHA256"));
        int hashLength = mac.getMacLength();
        int blocks = (lengthBytes + hashLength - 1) / hashLength;
        byte[] output = new byte[blocks * hashLength];
        byte[] u = new byte[hashLength];
        byte[] next = new byte[hashLength];
        byte[] t = new byte[hashLength];
        try {
            for (int block = 1; block <= blocks; block++) {
                mac.update(salt);
                mac.update((byte) (block >>> 24));
                mac.update((byte) (block >>> 16));
                mac.update((byte) (block >>> 8));
                mac.update((byte) block);
                mac.doFinal(u, 0);
                System.arraycopy(u, 0, t, 0, hashLength);
                for (int round = 1; round < iterations; round++) {
                    mac.update(u);
                    mac.doFinal(next, 0);
                    for (int index = 0; index < hashLength; index++) {
                        t[index] ^= next[index];
                    }
                    byte[] swap = u;
                    u = next;
                    next = swap;
                }
                System.arraycopy(t, 0, output, (block - 1) * hashLength, hashLength);
            }
            return Arrays.copyOf(output, lengthBytes);
        } finally {
            CryptoSupport.wipe(output);
            CryptoSupport.wipe(u);
            CryptoSupport.wipe(next);
            CryptoSupport.wipe(t);
        }
    }

    private static BackupCryptoException invalid(String message) {
        return new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT, message);
    }

    private static BackupCryptoException corrupt(String message) {
        return new BackupCryptoException(BackupCryptoException.Code.CORRUPT_CONTAINER, message);
    }
}
