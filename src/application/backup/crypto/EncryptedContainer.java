package application.backup.crypto;

import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 加密备份容器的公共定义：文件布局、头部记录、写入/读取入口常量。
 *
 * <p>容器布局（大端序）：</p>
 * <pre>
 * magic 'FABK'（4B） + u16 containerVersion（当前 1） + u32 headerLength
 * + headerJson（UTF-8） + chunk[0..chunkCount-1]
 * </pre>
 *
 * <p>每个 chunk 的密文 = AES-256-GCM(明文块) + 16 字节 tag；除最后一块外明文块长度都是
 * chunkSize。因此 {@code ciphertextBytes == plaintextBytes + chunkCount * 16}。nonce 为
 * 8 字节随机前缀 + 4 字节大端 chunkIndex；每块 AAD 为 SHA-256(headerJson) + 4 字节大端
 * chunkIndex。头部/容器大小上限分别为 1 MiB / 80 GiB。</p>
 *
 * <p>写入与读取分别委托给 {@link BackupContainerWriter} 和 {@link BackupContainerReader}；
 * 本类同时提供同名便捷静态入口，方便调用方只依赖一个类型。</p>
 */
public final class EncryptedContainer {

    public static final String CONTAINER_FORMAT = "FABK-1";
    public static final int CONTAINER_VERSION = 1;
    public static final int MAGIC_BYTES = 4;
    public static final int PREFIX_BYTES = 10;
    public static final int HEADER_MAX_BYTES = 1_048_576;
    public static final long CONTAINER_MAX_BYTES = 80L * 1024L * 1024L * 1024L;
    public static final int TAG_BYTES = 16;
    public static final int NONCE_PREFIX_BYTES = 8;
    public static final int NONCE_BYTES = 12;
    public static final int MIN_CHUNK_SIZE = 65_536;
    public static final int MAX_CHUNK_SIZE = 4_194_304;
    public static final int DEFAULT_CHUNK_SIZE = 1_048_576;

    private static final Set<String> HEADER_FIELDS = Set.of("containerFormat",
            "containerVersion", "backupId", "workspaceId", "keyVersion", "createdAt",
            "chunkSize", "chunkCount", "plaintextBytes", "ciphertextBytes",
            "noncePrefixBase64", "plaintextSha256");

    private EncryptedContainer() {
    }

    /** 容器头。字段全部参与范围/一致性校验，避免用被篡改的长度做内存分配。 */
    public record ContainerHeader(
            String containerFormat,
            int containerVersion,
            String backupId,
            String workspaceId,
            int keyVersion,
            Instant createdAt,
            int chunkSize,
            int chunkCount,
            long plaintextBytes,
            long ciphertextBytes,
            String noncePrefixBase64,
            String plaintextSha256) {

        public ContainerHeader {
            if (!CONTAINER_FORMAT.equals(containerFormat)) {
                throw new BackupCryptoException(
                        BackupCryptoException.Code.UNSUPPORTED_VERSION,
                        "不支持的容器格式");
            }
            if (containerVersion != CONTAINER_VERSION) {
                throw new BackupCryptoException(
                        BackupCryptoException.Code.UNSUPPORTED_VERSION,
                        "不支持的容器版本");
            }
            CryptoSupport.requireBackupId(backupId);
            CryptoSupport.requireWorkspaceId(workspaceId);
            if (keyVersion < 1) {
                throw invalid("密钥版本不合法");
            }
            if (createdAt == null) {
                throw invalid("创建时间为空");
            }
            if (chunkSize < MIN_CHUNK_SIZE || chunkSize > MAX_CHUNK_SIZE) {
                throw invalid("分块大小越界");
            }
            if (chunkCount < 1) {
                throw invalid("分块数量无效");
            }
            if (plaintextBytes < 0) {
                throw invalid("明文长度无效");
            }
            if (plaintextBytes > CONTAINER_MAX_BYTES) {
                throw limit("明文长度超过容器上限");
            }
            long expectedChunks = plaintextBytes == 0 ? 1
                    : (plaintextBytes - 1) / chunkSize + 1;
            if (expectedChunks > Integer.MAX_VALUE) {
                throw limit("分块数量超过上限");
            }
            if (chunkCount != (int) expectedChunks) {
                throw invalid("分块数量与明文长度不一致");
            }
            if (plaintextBytes > Long.MAX_VALUE - (long) chunkCount * TAG_BYTES) {
                throw limit("密文长度溢出");
            }
            long expectedCiphertext = plaintextBytes + (long) chunkCount * TAG_BYTES;
            if (ciphertextBytes != expectedCiphertext) {
                throw invalid("密文长度与明文/分块数量不一致");
            }
            if (ciphertextBytes > CONTAINER_MAX_BYTES) {
                throw limit("容器长度超过上限");
            }
            CryptoSupport.decodeBase64(noncePrefixBase64,
                    BackupCryptoException.Code.INVALID_ARGUMENT, "noncePrefix",
                    NONCE_PREFIX_BYTES, NONCE_PREFIX_BYTES);
            if (!CryptoSupport.isLowerHex64(plaintextSha256)) {
                throw invalid("明文字节哈希不是合法的 SHA-256 十六进制");
            }
        }

        public Map<String, Object> toJsonMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("containerFormat", containerFormat);
            map.put("containerVersion", containerVersion);
            map.put("backupId", backupId);
            map.put("workspaceId", workspaceId);
            map.put("keyVersion", keyVersion);
            map.put("createdAt", createdAt.toString());
            map.put("chunkSize", chunkSize);
            map.put("chunkCount", chunkCount);
            map.put("plaintextBytes", plaintextBytes);
            map.put("ciphertextBytes", ciphertextBytes);
            map.put("noncePrefixBase64", noncePrefixBase64);
            map.put("plaintextSha256", plaintextSha256);
            return map;
        }

        /** 严格反序列化；结构/范围错误统一按 CORRUPT_CONTAINER 处理。 */
        public static ContainerHeader fromJson(Map<String, Object> json) {
            CryptoJson.requireExactKeys(json, HEADER_FIELDS);
            String containerFormat = CryptoJson.requireString(json, "containerFormat");
            int containerVersion = CryptoJson.requireInt(json, "containerVersion", 0,
                    Integer.MAX_VALUE);
            String backupId = CryptoJson.requireString(json, "backupId");
            String workspaceId = CryptoJson.requireString(json, "workspaceId");
            int keyVersion = CryptoJson.requireInt(json, "keyVersion", 1,
                    Integer.MAX_VALUE);
            Instant createdAt = CryptoJson.requireInstant(json, "createdAt");
            int chunkSize = CryptoJson.requireInt(json, "chunkSize", 1,
                    Integer.MAX_VALUE);
            int chunkCount = CryptoJson.requireInt(json, "chunkCount", 1,
                    Integer.MAX_VALUE);
            // 先解析为 long，再交给 ContainerHeader 区分“字段越界（LIMIT_EXCEEDED）”
            // 与“长度不一致（CORRUPT_CONTAINER）”。
            long plaintextBytes = CryptoJson.requireLong(json, "plaintextBytes", 0,
                    Long.MAX_VALUE);
            long ciphertextBytes = CryptoJson.requireLong(json, "ciphertextBytes", 0,
                    Long.MAX_VALUE);
            String noncePrefixBase64 = CryptoJson.requireString(json, "noncePrefixBase64");
            String plaintextSha256 = CryptoJson.requireString(json, "plaintextSha256");
            try {
                return new ContainerHeader(containerFormat, containerVersion, backupId,
                        workspaceId, keyVersion, createdAt, chunkSize, chunkCount,
                        plaintextBytes, ciphertextBytes, noncePrefixBase64,
                        plaintextSha256);
            } catch (BackupCryptoException e) {
                if (e.code() == BackupCryptoException.Code.UNSUPPORTED_VERSION) {
                    throw e;
                }
                throw new BackupCryptoException(
                        BackupCryptoException.Code.CORRUPT_CONTAINER,
                        "容器头字段无效");
            }
        }
    }

    /** 写入结果：头部、尺寸、分块数量、整个容器文件 SHA-256 与头 JSON 字节数。 */
    public record ContainerInfo(
            ContainerHeader header,
            long plaintextBytes,
            long ciphertextBytes,
            int chunkCount,
            String containerSha256,
            int headerBytes) {

        public ContainerInfo {
            if (header == null) {
                throw invalid("容器头为空");
            }
            if (plaintextBytes != header.plaintextBytes()
                    || ciphertextBytes != header.ciphertextBytes()
                    || chunkCount != header.chunkCount()) {
                throw invalid("容器结果与头部不一致");
            }
            if (!CryptoSupport.isLowerHex64(containerSha256)) {
                throw invalid("容器哈希不是合法的 SHA-256 十六进制");
            }
            if (headerBytes < 1 || headerBytes > HEADER_MAX_BYTES) {
                throw invalid("容器头长度无效");
            }
        }
    }

    /** 便捷入口：默认 1 MiB 分块。 */
    public static ContainerInfo write(Path plaintextArchive, Path output,
            BackupKeyBundle bundle, String backupId, String workspaceId) {
        return BackupContainerWriter.write(plaintextArchive, output, bundle, backupId,
                workspaceId, DEFAULT_CHUNK_SIZE);
    }

    /** 便捷入口：指定分块大小。 */
    public static ContainerInfo write(Path plaintextArchive, Path output,
            BackupKeyBundle bundle, String backupId, String workspaceId, int chunkSize) {
        return BackupContainerWriter.write(plaintextArchive, output, bundle, backupId,
                workspaceId, chunkSize);
    }

    public static ContainerHeader readHeader(Path container) {
        return BackupContainerReader.readHeader(container);
    }

    public static ContainerHeader decryptTo(Path container, BackupKeyBundle bundle,
            Path output) {
        return BackupContainerReader.decryptTo(container, bundle, output);
    }

    public static ContainerHeader verify(Path container, BackupKeyBundle bundle) {
        return BackupContainerReader.verify(container, bundle);
    }

    /** nonce = 8B 前缀 + 4B 大端分块序号。 */
    static byte[] chunkNonce(byte[] prefix, int chunkIndex) {
        if (prefix == null || prefix.length != NONCE_PREFIX_BYTES) {
            throw invalid("nonce 前缀长度无效");
        }
        if (chunkIndex < 0) {
            throw invalid("分块序号无效");
        }
        byte[] nonce = new byte[NONCE_BYTES];
        System.arraycopy(prefix, 0, nonce, 0, NONCE_PREFIX_BYTES);
        nonce[8] = (byte) (chunkIndex >>> 24);
        nonce[9] = (byte) (chunkIndex >>> 16);
        nonce[10] = (byte) (chunkIndex >>> 8);
        nonce[11] = (byte) chunkIndex;
        return nonce;
    }

    /** AAD = SHA-256(headerJson) + 4B 大端分块序号。 */
    static byte[] chunkAad(byte[] headerHash, int chunkIndex) {
        if (headerHash == null || headerHash.length != 32) {
            throw invalid("头部哈希长度无效");
        }
        if (chunkIndex < 0) {
            throw invalid("分块序号无效");
        }
        byte[] aad = new byte[36];
        System.arraycopy(headerHash, 0, aad, 0, 32);
        aad[32] = (byte) (chunkIndex >>> 24);
        aad[33] = (byte) (chunkIndex >>> 16);
        aad[34] = (byte) (chunkIndex >>> 8);
        aad[35] = (byte) chunkIndex;
        return aad;
    }

    private static BackupCryptoException invalid(String message) {
        return new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT, message);
    }

    private static BackupCryptoException limit(String message) {
        return new BackupCryptoException(BackupCryptoException.Code.LIMIT_EXCEEDED, message);
    }
}
