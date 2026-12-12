package application.sync;

import application.backup.crypto.RecoveryCredential;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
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
 * 同步记录信封编解码（契约 §2/§3.1/§3.2/§3.3）。
 *
 * <ul>
 *   <li>通用密文包：AES-256-GCM（12B nonce、128-bit tag），AAD 绑定
 *       {@code FA-SYNC-RECORD/1|workspaceId|entityType|entityId|revision|keyVersion}；</li>
 *   <li>payload = base64(UTF8(JSON({v,alg,keyVersion,nonce,ciphertext})))，服务端不解析；</li>
 *   <li>KEY_ENVELOPE：恢复凭据 16B → PBKDF2-HMAC-SHA256(210000) → AES-256-GCM 包裹
 *       {@code {"format":"FA-SYNC-KEY/1",...,"syncKey":"<b64>"}}，AAD 绑定 workspace/version/
 *       envelopeId/salt；信封 JSON 原样上传，不再用 syncKey 二次加密。</li>
 * </ul>
 *
 * <p>所有密钥/明文缓冲区在 finally 中清零；异常信息不包含密钥材料。</p>
 */
public final class SyncEnvelopeCodec {

    public static final int RECORD_VERSION = 1;
    public static final String ALGORITHM = "AES-256-GCM";
    public static final String KDF = "PBKDF2-HMAC-SHA256";
    public static final int PBKDF2_ITERATIONS = 210_000;
    public static final int SALT_BYTES = 16;
    public static final int NONCE_BYTES = 12;
    public static final int TAG_BITS = 128;
    public static final int SYNC_KEY_BYTES = 32;
    public static final String RECORD_AAD_PREFIX = "FA-SYNC-RECORD/1";
    /** 确定性 nonce 派生域分隔前缀（与随机 nonce 的普通记录明确区分）。 */
    public static final String NONCE_DERIVATION_PREFIX = "FA-SYNC-NONCE/1";
    public static final String ENVELOPE_AAD_PREFIX = "FA-SYNC-ENVELOPE/1";
    public static final String KEY_PLAINTEXT_FORMAT = "FA-SYNC-KEY/1";
    public static final int MAX_PLAINTEXT_BYTES = 262_144;
    public static final int MAX_PAYLOAD_CHARS = 400_000;

    private static final Set<String> PAYLOAD_FIELDS =
            Set.of("v", "alg", "keyVersion", "nonce", "ciphertext");
    private static final Set<String> ENVELOPE_FIELDS = Set.of("v", "alg", "kdf", "iterations",
            "envelopeId", "workspaceId", "keyVersion", "salt", "nonce", "ciphertext", "aad");
    private static final Set<String> KEY_PLAINTEXT_FIELDS =
            Set.of("format", "workspaceId", "keyVersion", "syncKey");

    private SyncEnvelopeCodec() {
    }

    // ------------------------------------------------------------ records

    /** AAD 文本：四元组绑定，防止服务端调换记录。 */
    public static String recordAad(String workspaceId, String entityType, String entityId,
                                   int revision, int keyVersion) {
        requireText(workspaceId, "workspaceId");
        requireText(entityType, "entityType");
        requireText(entityId, "entityId");
        if (revision < 1 || revision > 1_000_000) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "revision 越界");
        }
        if (keyVersion < 1) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "keyVersion 越界");
        }
        return RECORD_AAD_PREFIX + "|" + workspaceId + "|" + entityType + "|" + entityId
                + "|" + revision + "|" + keyVersion;
    }

    /** 随机 nonce 加密一条记录，返回上传用的 opaque payload。 */
    public static String sealRecord(byte[] syncKey, String workspaceId, String entityType,
                                    String entityId, int revision, int keyVersion,
                                    byte[] plaintext) {
        return sealRecordWithNonce(syncKey, workspaceId, entityType, entityId, revision,
                keyVersion, plaintext, randomBytes(NONCE_BYTES));
    }

    /** 指定 nonce 加密（金标/测试用）；nonce 不得复用。 */
    public static String sealRecordWithNonce(byte[] syncKey, String workspaceId, String entityType,
                                             String entityId, int revision, int keyVersion,
                                             byte[] plaintext, byte[] nonce) {
        requireKey(syncKey);
        if (plaintext == null || plaintext.length == 0 || plaintext.length > MAX_PLAINTEXT_BYTES) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "记录明文长度无效");
        }
        requireNonce(nonce);
        byte[] aad = recordAad(workspaceId, entityType, entityId, revision, keyVersion)
                .getBytes(StandardCharsets.UTF_8);
        byte[] ciphertext = null;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(syncKey, "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad);
            ciphertext = cipher.doFinal(plaintext);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("v", RECORD_VERSION);
            payload.put("alg", ALGORITHM);
            payload.put("keyVersion", keyVersion);
            payload.put("nonce", base64(nonce));
            payload.put("ciphertext", base64(ciphertext));
            String json = SyncJson.write(payload);
            return base64(SyncJson.utf8(json));
        } catch (GeneralSecurityException e) {
            throw new SyncException(SyncException.Code.CRYPTO_FAILURE, "记录加密失败", e);
        } finally {
            wipe(aad);
            wipe(ciphertext);
        }
    }

    /**
     * 确定性加密：同一 {@code (workspace, type, id, revision, keyVersion, plaintext)} 必须得到
     * 逐字节相同的 payload（契约 §3.2 日程确定性要求）。nonce 由
     * {@code HMAC-SHA256(syncKey, "FA-SYNC-NONCE/1|" + aad + "|" + sha256(plaintext))} 的前 12 字节
     * 派生：内容相同 → nonce 相同（服务端按 payload 哈希幂等去重），内容不同 → nonce 不同
     * （不会在 AES-GCM 下复用 nonce）。
     *
     * <p>该模式只用于桌面发布的 SCHEDULE 等“同 revision 幂等重发”记录；SESSION 由移动端随机
     * nonce 加密，桌面只解密。</p>
     */
    public static String sealRecordDeterministic(byte[] syncKey, String workspaceId,
                                                 String entityType, String entityId, int revision,
                                                 int keyVersion, byte[] plaintext) {
        requireKey(syncKey);
        if (plaintext == null || plaintext.length == 0 || plaintext.length > MAX_PLAINTEXT_BYTES) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "记录明文长度无效");
        }
        String aadText = recordAad(workspaceId, entityType, entityId, revision, keyVersion);
        byte[] digest = null;
        byte[] material = null;
        byte[] full = null;
        byte[] nonce = null;
        try {
            digest = MessageDigest.getInstance("SHA-256").digest(plaintext);
            material = (NONCE_DERIVATION_PREFIX + "|" + aadText + "|"
                    + java.util.HexFormat.of().formatHex(digest))
                    .getBytes(StandardCharsets.UTF_8);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(syncKey, "HmacSHA256"));
            full = mac.doFinal(material);
            nonce = java.util.Arrays.copyOf(full, NONCE_BYTES);
            return sealRecordWithNonce(syncKey, workspaceId, entityType, entityId, revision,
                    keyVersion, plaintext, nonce);
        } catch (GeneralSecurityException e) {
            throw new SyncException(SyncException.Code.CRYPTO_FAILURE, "确定性记录加密失败", e);
        } finally {
            wipe(digest);
            wipe(material);
            wipe(full);
            wipe(nonce);
        }
    }

    /** 解一条记录；payload 结构或 AAD 不匹配抛 {@link SyncException}。 */
    public static byte[] openRecord(String payload, byte[] syncKey, String workspaceId,
                                    String entityType, String entityId, int revision) {
        requireKey(syncKey);
        Map<String, Object> root = parsePayload(payload);
        int keyVersion = SyncJson.requireInt(root, "keyVersion", "record", 1, Integer.MAX_VALUE);
        byte[] nonce = decodeBase64(SyncJson.requireString(root, "nonce", "record"), "nonce");
        byte[] ciphertext = decodeBase64(SyncJson.requireString(root, "ciphertext", "record"),
                "ciphertext");
        requireNonce(nonce);
        if (ciphertext.length <= TAG_BITS / 8) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, "记录密文长度无效");
        }
        byte[] aad = recordAad(workspaceId, entityType, entityId, revision, keyVersion)
                .getBytes(StandardCharsets.UTF_8);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(syncKey, "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad);
            return cipher.doFinal(ciphertext);
        } catch (AEADBadTagException e) {
            throw new SyncException(SyncException.Code.CRYPTO_FAILURE,
                    "记录解密失败：密钥、AAD 或内容不匹配");
        } catch (GeneralSecurityException e) {
            throw new SyncException(SyncException.Code.CRYPTO_FAILURE, "记录解密失败", e);
        } finally {
            wipe(aad);
            wipe(nonce);
            wipe(ciphertext);
        }
    }

    /** 只读 payload 里的 keyVersion（选择历史密钥用）。 */
    public static int keyVersionOf(String payload) {
        Map<String, Object> root = parsePayload(payload);
        return SyncJson.requireInt(root, "keyVersion", "record", 1, Integer.MAX_VALUE);
    }

    private static Map<String, Object> parsePayload(String payload) {
        if (payload == null || payload.isBlank() || payload.length() > MAX_PAYLOAD_CHARS) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, "记录 payload 长度无效");
        }
        byte[] json = decodeBase64(payload, "payload");
        try {
            String text = new String(json, StandardCharsets.UTF_8);
            Map<String, Object> root = SyncJson.parseObject(text, "record payload");
            SyncJson.requireKeys(root, "record payload", PAYLOAD_FIELDS.toArray(String[]::new));
            if (root.size() != PAYLOAD_FIELDS.size()) {
                throw new SyncException(SyncException.Code.INVALID_RECORD, "记录 payload 字段集合不匹配");
            }
            int version = SyncJson.requireInt(root, "v", "record", 1, 1);
            String algorithm = SyncJson.requireString(root, "alg", "record");
            if (version != RECORD_VERSION || !ALGORITHM.equals(algorithm)) {
                throw new SyncException(SyncException.Code.INVALID_RECORD, "不支持的记录版本或算法");
            }
            return root;
        } finally {
            wipe(json);
        }
    }

    // ----------------------------------------------------------- envelope

    /** 用恢复凭据生成 KEK + 信封 JSON（随机 salt/nonce/envelopeId）。 */
    public static String createKeyEnvelope(RecoveryCredential credential, String workspaceId,
                                           int keyVersion, byte[] syncKey) {
        if (credential == null) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "恢复凭据为空");
        }
        byte[] secret = credential.secretBytes();
        try {
            return createKeyEnvelope(secret, workspaceId, keyVersion, syncKey);
        } finally {
            wipe(secret);
        }
    }

    /** 16 字节恢复凭据熵版本（测试/无 RecoveryCredential 对象时使用）。 */
    public static String createKeyEnvelope(byte[] credentialSecret, String workspaceId,
                                           int keyVersion, byte[] syncKey) {
        return createKeyEnvelope(credentialSecret, workspaceId, keyVersion, syncKey,
                randomBytes(SALT_BYTES), randomBytes(NONCE_BYTES), UUID.randomUUID().toString());
    }

    /** 确定性参数版本（测试用；salt/nonce 不得在真实使用中复用）。 */
    public static String createKeyEnvelope(byte[] credentialSecret, String workspaceId,
                                           int keyVersion, byte[] syncKey, byte[] salt,
                                           byte[] nonce, String envelopeId) {
        if (credentialSecret == null || credentialSecret.length != 16) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "恢复凭据必须为 16 字节");
        }
        requireKey(syncKey);
        requireText(workspaceId, "workspaceId");
        if (keyVersion < 1) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "keyVersion 越界");
        }
        if (salt == null || salt.length != SALT_BYTES) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "salt 必须为 16 字节");
        }
        requireNonce(nonce);
        requireText(envelopeId, "envelopeId");
        String saltB64 = base64(salt);
        String aadText = ENVELOPE_AAD_PREFIX + "|" + workspaceId + "|" + keyVersion + "|"
                + envelopeId + "|" + saltB64;
        byte[] aad = aadText.getBytes(StandardCharsets.UTF_8);
        byte[] kek = null;
        byte[] plaintext = null;
        byte[] ciphertext = null;
        try {
            kek = deriveKek(credentialSecret, salt, PBKDF2_ITERATIONS);
            Map<String, Object> keyPayload = new LinkedHashMap<>();
            keyPayload.put("format", KEY_PLAINTEXT_FORMAT);
            keyPayload.put("workspaceId", workspaceId);
            keyPayload.put("keyVersion", keyVersion);
            keyPayload.put("syncKey", base64(syncKey));
            plaintext = SyncJson.utf8(SyncJson.write(keyPayload));
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(kek, "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad);
            ciphertext = cipher.doFinal(plaintext);
            Map<String, Object> envelope = new LinkedHashMap<>();
            envelope.put("v", RECORD_VERSION);
            envelope.put("alg", ALGORITHM);
            envelope.put("kdf", KDF);
            envelope.put("iterations", PBKDF2_ITERATIONS);
            envelope.put("envelopeId", envelopeId);
            envelope.put("workspaceId", workspaceId);
            envelope.put("keyVersion", keyVersion);
            envelope.put("salt", saltB64);
            envelope.put("nonce", base64(nonce));
            envelope.put("ciphertext", base64(ciphertext));
            envelope.put("aad", base64(aad));
            return SyncJson.write(envelope);
        } catch (GeneralSecurityException e) {
            throw new SyncException(SyncException.Code.CRYPTO_FAILURE, "同步密钥信封加密失败", e);
        } finally {
            wipe(kek);
            wipe(plaintext);
            wipe(ciphertext);
            wipe(aad);
        }
    }

    /**
     * 用恢复凭据解开 KEY_ENVELOPE，返回 syncKey（32B）；错误统一为
     * {@link SyncException.Code#CRYPTO_FAILURE}，不区分凭据错误与密文损坏。
     */
    public static byte[] openKeyEnvelope(String envelopeJson, byte[] credentialSecret,
                                         String expectedWorkspaceId, int expectedKeyVersion) {
        if (credentialSecret == null || credentialSecret.length != 16) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "恢复凭据必须为 16 字节");
        }
        Map<String, Object> root = SyncJson.parseObject(envelopeJson, "key envelope");
        SyncJson.requireKeys(root, "key envelope", ENVELOPE_FIELDS.toArray(String[]::new));
        if (root.size() != ENVELOPE_FIELDS.size()) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, "同步密钥信封字段集合不匹配");
        }
        int version = SyncJson.requireInt(root, "v", "envelope", 1, 1);
        String algorithm = SyncJson.requireString(root, "alg", "envelope");
        String kdf = SyncJson.requireString(root, "kdf", "envelope");
        int iterations = SyncJson.requireInt(root, "iterations", "envelope",
                PBKDF2_ITERATIONS, PBKDF2_ITERATIONS);
        if (version != RECORD_VERSION || !ALGORITHM.equals(algorithm) || !KDF.equals(kdf)) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, "不支持的同步密钥信封算法");
        }
        String envelopeId = SyncJson.requireString(root, "envelopeId", "envelope");
        String workspaceId = SyncJson.requireString(root, "workspaceId", "envelope");
        int keyVersion = SyncJson.requireInt(root, "keyVersion", "envelope", 1, Integer.MAX_VALUE);
        if (expectedWorkspaceId != null && !expectedWorkspaceId.equals(workspaceId)) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, "信封工作区不匹配");
        }
        if (expectedKeyVersion > 0 && expectedKeyVersion != keyVersion) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, "信封密钥版本不匹配");
        }
        String saltB64 = SyncJson.requireString(root, "salt", "envelope");
        byte[] salt = decodeBase64(saltB64, "salt");
        if (salt.length != SALT_BYTES) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, "信封 salt 长度无效");
        }
        byte[] nonce = decodeBase64(SyncJson.requireString(root, "nonce", "envelope"), "nonce");
        requireNonce(nonce);
        byte[] ciphertext = decodeBase64(SyncJson.requireString(root, "ciphertext", "envelope"),
                "ciphertext");
        byte[] storedAad = decodeBase64(SyncJson.requireString(root, "aad", "envelope"), "aad");
        String expectedAadText = ENVELOPE_AAD_PREFIX + "|" + workspaceId + "|" + keyVersion
                + "|" + envelopeId + "|" + saltB64;
        byte[] expectedAad = expectedAadText.getBytes(StandardCharsets.UTF_8);
        byte[] kek = null;
        byte[] plaintext = null;
        try {
            if (!MessageDigest.isEqual(storedAad, expectedAad)) {
                throw new SyncException(SyncException.Code.CRYPTO_FAILURE, "信封 AAD 校验失败");
            }
            kek = deriveKek(credentialSecret, salt, iterations);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(kek, "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(storedAad);
            try {
                plaintext = cipher.doFinal(ciphertext);
            } catch (AEADBadTagException e) {
                throw new SyncException(SyncException.Code.CRYPTO_FAILURE,
                        "恢复凭据错误或同步密钥信封损坏");
            }
            Map<String, Object> payload = SyncJson.parseObject(
                    new String(plaintext, StandardCharsets.UTF_8), "key envelope plaintext");
            SyncJson.requireKeys(payload, "key envelope plaintext",
                    KEY_PLAINTEXT_FIELDS.toArray(String[]::new));
            if (payload.size() != KEY_PLAINTEXT_FIELDS.size()
                    || !KEY_PLAINTEXT_FORMAT.equals(SyncJson.requireString(payload, "format",
                    "key plaintext"))
                    || !workspaceId.equals(SyncJson.requireString(payload, "workspaceId",
                    "key plaintext"))
                    || keyVersion != SyncJson.requireInt(payload, "keyVersion", "key plaintext",
                    1, Integer.MAX_VALUE)) {
                throw new SyncException(SyncException.Code.INVALID_RECORD, "同步密钥信封明文不匹配");
            }
            byte[] syncKey = decodeBase64(SyncJson.requireString(payload, "syncKey", "key plaintext"),
                    "syncKey");
            if (syncKey.length != SYNC_KEY_BYTES) {
                wipe(syncKey);
                throw new SyncException(SyncException.Code.INVALID_RECORD, "同步密钥长度无效");
            }
            return syncKey;
        } catch (GeneralSecurityException e) {
            throw new SyncException(SyncException.Code.CRYPTO_FAILURE, "同步密钥信封解密失败", e);
        } finally {
            wipe(kek);
            wipe(plaintext);
            wipe(salt);
            wipe(nonce);
            wipe(ciphertext);
            wipe(storedAad);
            wipe(expectedAad);
        }
    }

    /** RFC 2898 PBKDF2-HMAC-SHA256（与 3.5-A 恢复信封同参数）。 */
    public static byte[] deriveKek(byte[] password, byte[] salt, int iterations) {
        if (password == null || salt == null || iterations < 1) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "PBKDF2 参数无效");
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(password, "HmacSHA256"));
            int hashLength = mac.getMacLength();
            int blocks = (SYNC_KEY_BYTES + hashLength - 1) / hashLength;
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
                byte[] result = java.util.Arrays.copyOf(output, SYNC_KEY_BYTES);
                wipe(output);
                return result;
            } finally {
                wipe(output);
                wipe(u);
                wipe(next);
                wipe(t);
            }
        } catch (GeneralSecurityException e) {
            throw new SyncException(SyncException.Code.CRYPTO_FAILURE, "PBKDF2 密钥派生失败", e);
        }
    }

    // -------------------------------------------------------------- utils

    public static String sha256Hex(byte[] data) {
        if (data == null) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "哈希输入为空");
        }
        try {
            return java.util.HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(data));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    public static String sha256Hex(String text) {
        return sha256Hex(text == null ? new byte[0] : text.getBytes(StandardCharsets.UTF_8));
    }

    public static byte[] randomBytes(int length) {
        if (length < 1) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "随机字节长度无效");
        }
        byte[] bytes = new byte[length];
        new java.security.SecureRandom().nextBytes(bytes);
        return bytes;
    }

    public static void wipe(byte[] bytes) {
        SyncKeyDerivation.wipe(bytes);
    }

    private static void requireKey(byte[] key) {
        if (key == null || key.length != SYNC_KEY_BYTES) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "同步密钥必须为 32 字节");
        }
    }

    private static void requireNonce(byte[] nonce) {
        if (nonce == null || nonce.length != NONCE_BYTES) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "nonce 必须为 12 字节");
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, name + " 不能为空");
        }
    }

    private static String base64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static byte[] decodeBase64(String text, String field) {
        if (text == null || text.isBlank()) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, field + " 为空");
        }
        try {
            return Base64.getDecoder().decode(text);
        } catch (IllegalArgumentException e) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, field + " 不是合法 Base64");
        }
    }
}
