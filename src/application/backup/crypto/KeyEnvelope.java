package application.backup.crypto;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 恢复信封：用恢复凭据派生的 KEK 对“工作区主密钥 + 备份 DEK”做 AES-256-GCM 包裹后的元数据。
 *
 * <p>信封本身可以安全地随备份上传/保存；没有恢复凭据无法解出任何密钥。所有字段在构造和
 * 反序列化时严格校验（Base64、长度、算法名、迭代次数范围），{@link #toString()} 不输出
 * 密文、salt、nonce 或 AAD 内容。</p>
 */
public record KeyEnvelope(
        String envelopeId,
        String workspaceId,
        String envelopeType,
        int keyVersion,
        String kdf,
        int iterations,
        String saltBase64,
        String cipher,
        String nonceBase64,
        String ciphertextBase64,
        String aadBase64,
        String label,
        Instant createdAt) {

    public static final String TYPE_RECOVERY = "RECOVERY";
    public static final String KDF_PBKDF2_HMAC_SHA256 = "PBKDF2-HMAC-SHA256";
    public static final String CIPHER_AES_256_GCM = "AES-256-GCM";

    public static final int MIN_ITERATIONS = 100_000;
    public static final int MAX_ITERATIONS = 2_000_000;
    public static final int SALT_MAX_BYTES = 64;
    public static final int NONCE_BYTES = 12;
    public static final int CIPHERTEXT_MAX_BYTES = 4096;
    public static final int AAD_MAX_BYTES = 512;

    private static final Pattern ENVELOPE_ID = Pattern.compile("[A-Za-z0-9-]{1,64}");
    private static final int LABEL_MAX_CHARS = 256;
    private static final Set<String> FIELDS = Set.of(
            "envelopeId", "workspaceId", "envelopeType", "keyVersion", "kdf",
            "iterations", "saltBase64", "cipher", "nonceBase64",
            "ciphertextBase64", "aadBase64", "label", "createdAt");

    public KeyEnvelope {
        if (envelopeId == null || !ENVELOPE_ID.matcher(envelopeId).matches()) {
            throw invalid("信封标识不合法");
        }
        if (!CryptoSupport.isValidWorkspaceId(workspaceId)) {
            throw invalid("信封工作区标识不合法");
        }
        if (!TYPE_RECOVERY.equals(envelopeType)) {
            throw new BackupCryptoException(BackupCryptoException.Code.UNSUPPORTED_VERSION,
                    "不支持的信封类型");
        }
        if (keyVersion < 1) {
            throw invalid("信封密钥版本不合法");
        }
        if (!KDF_PBKDF2_HMAC_SHA256.equals(kdf)) {
            throw new BackupCryptoException(BackupCryptoException.Code.UNSUPPORTED_VERSION,
                    "不支持的密钥派生算法");
        }
        if (iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS) {
            throw invalid("PBKDF2 迭代次数越界");
        }
        CryptoSupport.decodeBase64(saltBase64, BackupCryptoException.Code.INVALID_ARGUMENT,
                "salt", 8, SALT_MAX_BYTES);
        if (!CIPHER_AES_256_GCM.equals(cipher)) {
            throw new BackupCryptoException(BackupCryptoException.Code.UNSUPPORTED_VERSION,
                    "不支持的加密算法");
        }
        CryptoSupport.decodeBase64(nonceBase64, BackupCryptoException.Code.INVALID_ARGUMENT,
                "nonce", NONCE_BYTES, NONCE_BYTES);
        CryptoSupport.decodeBase64(ciphertextBase64,
                BackupCryptoException.Code.INVALID_ARGUMENT, "ciphertext", 1,
                CIPHERTEXT_MAX_BYTES);
        CryptoSupport.decodeBase64(aadBase64, BackupCryptoException.Code.INVALID_ARGUMENT,
                "aad", 1, AAD_MAX_BYTES);
        if (label == null || label.length() > LABEL_MAX_CHARS) {
            throw invalid("信封标签不合法");
        }
        if (createdAt == null) {
            throw invalid("信封创建时间为空");
        }
    }

    /** 输出固定字段顺序的 JSON 对象（不包含任何明文密钥）。 */
    public Map<String, Object> toJsonMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("envelopeId", envelopeId);
        map.put("workspaceId", workspaceId);
        map.put("envelopeType", envelopeType);
        map.put("keyVersion", keyVersion);
        map.put("kdf", kdf);
        map.put("iterations", iterations);
        map.put("saltBase64", saltBase64);
        map.put("cipher", cipher);
        map.put("nonceBase64", nonceBase64);
        map.put("ciphertextBase64", ciphertextBase64);
        map.put("aadBase64", aadBase64);
        map.put("label", label);
        map.put("createdAt", createdAt.toString());
        return map;
    }

    /**
     * 严格反序列化：缺失/多余字段、类型错误、Base64 非法、长度或范围越界均拒绝。
     * 结构问题统一抛 {@code CORRUPT_CONTAINER}；算法/版本不支持抛 {@code UNSUPPORTED_VERSION}。
     */
    public static KeyEnvelope fromJson(Map<String, Object> json) {
        CryptoJson.requireExactKeys(json, FIELDS);
        String envelopeId = CryptoJson.requireString(json, "envelopeId");
        String workspaceId = CryptoJson.requireString(json, "workspaceId");
        String envelopeType = CryptoJson.requireString(json, "envelopeType");
        int keyVersion = CryptoJson.requireInt(json, "keyVersion", 1, Integer.MAX_VALUE);
        String kdf = CryptoJson.requireString(json, "kdf");
        int iterations = CryptoJson.requireInt(json, "iterations", MIN_ITERATIONS,
                MAX_ITERATIONS);
        String saltBase64 = CryptoJson.requireString(json, "saltBase64");
        String cipher = CryptoJson.requireString(json, "cipher");
        String nonceBase64 = CryptoJson.requireString(json, "nonceBase64");
        String ciphertextBase64 = CryptoJson.requireString(json, "ciphertextBase64");
        String aadBase64 = CryptoJson.requireString(json, "aadBase64");
        String label = CryptoJson.requireString(json, "label");
        Instant createdAt = CryptoJson.requireInstant(json, "createdAt");
        try {
            return new KeyEnvelope(envelopeId, workspaceId, envelopeType, keyVersion, kdf,
                    iterations, saltBase64, cipher, nonceBase64, ciphertextBase64, aadBase64,
                    label, createdAt);
        } catch (BackupCryptoException e) {
            if (e.code() == BackupCryptoException.Code.UNSUPPORTED_VERSION) {
                throw e;
            }
            throw new BackupCryptoException(BackupCryptoException.Code.CORRUPT_CONTAINER,
                    "恢复信封字段无效");
        }
    }

    @Override
    public String toString() {
        return "KeyEnvelope[envelopeId=" + envelopeId
                + ", workspaceId=" + workspaceId
                + ", keyVersion=" + keyVersion
                + ", iterations=" + iterations
                + ", label=" + label
                + ", createdAt=" + createdAt
                + ", ciphertext=<redacted>]";
    }

    private static BackupCryptoException invalid(String message) {
        return new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT, message);
    }
}
