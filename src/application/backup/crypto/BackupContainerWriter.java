package application.backup.crypto;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestOutputStream;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 加密备份容器写入器：AES-256-GCM 分块加密 + 原子替换。
 *
 * <p>写入流程：先流式计算明文 SHA-256 与分块数，生成头部和随机 nonce 前缀；再流式加密
 * 到同目录临时文件（同时计算整个容器 SHA-256），最后原子 move 到目标路径。头部必须
 * 先于密文写出，因此明文文件会被读两遍；任何一遍发现长度变化都会失败并删除临时文件。
 * 明文块缓冲最大 {@code chunkSize}（≤4 MiB），不会把整个备份读进内存。</p>
 */
public final class BackupContainerWriter {

    private BackupContainerWriter() {
    }

    /** 默认 1 MiB 分块。 */
    public static EncryptedContainer.ContainerInfo write(Path plaintextArchive, Path output,
            BackupKeyBundle bundle, String backupId, String workspaceId) {
        return write(plaintextArchive, output, bundle, backupId, workspaceId,
                EncryptedContainer.DEFAULT_CHUNK_SIZE);
    }

    /**
     * 加密写入备份容器。
     *
     * @param plaintextArchive 明文备份归档（不会被修改）
     * @param output           容器输出路径（已存在时原子替换）
     * @param bundle           工作区密钥束；使用其中 backupDek/keyVersion
     * @param backupId         备份标识（写入头部）
     * @param workspaceId      工作区标识；必须与 bundle 一致
     * @param chunkSize        分块大小，65536..4194304
     */
    public static EncryptedContainer.ContainerInfo write(Path plaintextArchive, Path output,
            BackupKeyBundle bundle, String backupId, String workspaceId, int chunkSize) {
        if (plaintextArchive == null || output == null || bundle == null) {
            throw invalid("备份明文、输出路径或密钥束为空");
        }
        CryptoSupport.requireBackupId(backupId);
        CryptoSupport.requireWorkspaceId(workspaceId);
        if (!workspaceId.equals(bundle.workspaceId())) {
            throw invalid("容器工作区与密钥束不一致");
        }
        if (chunkSize < EncryptedContainer.MIN_CHUNK_SIZE
                || chunkSize > EncryptedContainer.MAX_CHUNK_SIZE) {
            throw invalid("分块大小越界");
        }
        Path input = plaintextArchive.toAbsolutePath().normalize();
        Path target = output.toAbsolutePath().normalize();
        if (!Files.isRegularFile(input)) {
            throw invalid("备份明文不是普通文件");
        }
        if (input.equals(target)) {
            throw invalid("输出路径不能与明文相同");
        }

        long plaintextBytes;
        String plaintextSha256;
        try {
            plaintextBytes = Files.size(input);
            if (plaintextBytes > EncryptedContainer.CONTAINER_MAX_BYTES) {
                throw limit("备份明文超过容器上限");
            }
            plaintextSha256 = CryptoSupport.sha256Hex(input);
        } catch (IOException e) {
            throw invalid("读取备份明文失败");
        }
        long chunkCountLong = plaintextBytes == 0 ? 1
                : (plaintextBytes - 1) / chunkSize + 1;
        if (chunkCountLong > Integer.MAX_VALUE) {
            throw limit("分块数量超过上限");
        }
        int chunkCount = (int) chunkCountLong;
        long ciphertextBytes = plaintextBytes + (long) chunkCount * EncryptedContainer.TAG_BYTES;
        if (ciphertextBytes > EncryptedContainer.CONTAINER_MAX_BYTES) {
            throw limit("容器密文超过上限");
        }

        byte[] noncePrefix = CryptoSupport.randomBytes(EncryptedContainer.NONCE_PREFIX_BYTES);
        byte[] headerJson = new byte[0];
        byte[] headerHash = null;
        byte[] dek = null;
        byte[] chunkPlain = new byte[chunkSize];
        byte[] containerHash = null;
        boolean moved = false;
        Path temp = null;
        try {
            EncryptedContainer.ContainerHeader header = new EncryptedContainer.ContainerHeader(
                    EncryptedContainer.CONTAINER_FORMAT, EncryptedContainer.CONTAINER_VERSION,
                    backupId, workspaceId, bundle.keyVersion(), Instant.now(), chunkSize,
                    chunkCount, plaintextBytes, ciphertextBytes,
                    Base64.getEncoder().encodeToString(noncePrefix), plaintextSha256);
            headerJson = CryptoJson.write(header.toJsonMap()).getBytes(StandardCharsets.UTF_8);
            if (headerJson.length > EncryptedContainer.HEADER_MAX_BYTES) {
                throw limit("容器头超过上限");
            }
            long totalBytes = EncryptedContainer.PREFIX_BYTES + (long) headerJson.length
                    + ciphertextBytes;
            if (totalBytes > EncryptedContainer.CONTAINER_MAX_BYTES) {
                throw limit("容器总长度超过上限");
            }
            headerHash = CryptoSupport.sha256(headerJson);
            dek = bundle.copyDek();

            Files.createDirectories(target.getParent());
            temp = Files.createTempFile(target.getParent(), ".fa-backup-container-", ".tmp");
            CryptoSupport.restrictFile(temp);
            MessageDigest fileDigest = CryptoSupport.newSha256();
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING);
                    OutputStream raw = Channels.newOutputStream(channel);
                    DigestOutputStream out = new DigestOutputStream(
                            new BufferedOutputStream(raw, 64 * 1024), fileDigest)) {
                out.write(new byte[] {'F', 'A', 'B', 'K'});
                out.write((byte) (EncryptedContainer.CONTAINER_VERSION >>> 8));
                out.write((byte) EncryptedContainer.CONTAINER_VERSION);
                out.write((byte) (headerJson.length >>> 24));
                out.write((byte) (headerJson.length >>> 16));
                out.write((byte) (headerJson.length >>> 8));
                out.write((byte) headerJson.length);
                out.write(headerJson);
                writeChunks(input, out, dek, noncePrefix, headerHash, chunkPlain, chunkCount,
                        chunkSize, plaintextBytes, header.plaintextSha256());
                out.flush();
                channel.force(true);
            }
            containerHash = fileDigest.digest();
            CryptoSupport.moveReplacing(temp, target);
            moved = true;
            CryptoSupport.restrictFile(target);
            return new EncryptedContainer.ContainerInfo(header, plaintextBytes,
                    ciphertextBytes, chunkCount, CryptoSupport.hex(containerHash),
                    headerJson.length);
        } catch (GeneralSecurityException e) {
            throw new BackupCryptoException(
                    BackupCryptoException.Code.KEY_STORE_UNAVAILABLE,
                    "备份容器加密失败", e);
        } catch (IOException e) {
            throw new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT,
                    "写入加密备份容器失败", e);
        } finally {
            CryptoSupport.wipe(noncePrefix);
            CryptoSupport.wipe(headerHash);
            CryptoSupport.wipe(dek);
            CryptoSupport.wipe(chunkPlain);
            CryptoSupport.wipe(containerHash);
            if (!moved && temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // 临时文件只含密文；清理失败不影响失败闭合
                }
            }
        }
    }

    private static void writeChunks(Path input, OutputStream out, byte[] dek,
            byte[] noncePrefix, byte[] headerHash, byte[] chunkPlain, int chunkCount,
            int chunkSize, long plaintextBytes, String expectedSha256)
            throws IOException, GeneralSecurityException {
        MessageDigest contentDigest = CryptoSupport.newSha256();
        try (InputStream in = new BufferedInputStream(Files.newInputStream(input), 64 * 1024)) {
            for (int index = 0; index < chunkCount; index++) {
                int expected = index == chunkCount - 1
                        ? (int) (plaintextBytes - (long) index * chunkSize)
                        : chunkSize;
                int read = CryptoSupport.readFully(in, chunkPlain, expected);
                if (read != expected) {
                    throw invalid("备份明文在写入期间长度发生变化");
                }
                contentDigest.update(chunkPlain, 0, expected);
                byte[] nonce = null;
                byte[] aad = null;
                byte[] ciphertext = null;
                try {
                    nonce = EncryptedContainer.chunkNonce(noncePrefix, index);
                    aad = EncryptedContainer.chunkAad(headerHash, index);
                    ciphertext = encryptChunk(dek, nonce, aad, chunkPlain, expected);
                    out.write(ciphertext);
                } finally {
                    CryptoSupport.wipe(nonce);
                    CryptoSupport.wipe(aad);
                    CryptoSupport.wipe(ciphertext);
                    CryptoSupport.wipe(chunkPlain);
                }
            }
            if (in.read() != -1) {
                throw invalid("备份明文在写入期间长度发生变化");
            }
        }
        byte[] actual = contentDigest.digest();
        try {
            byte[] expected = CryptoSupport.decodeHex(expectedSha256, 32,
                    BackupCryptoException.Code.CORRUPT_CONTAINER, "plaintextSha256");
            try {
                if (!CryptoSupport.constantTimeEquals(actual, expected)) {
                    throw invalid("备份明文在写入期间发生变化");
                }
            } finally {
                CryptoSupport.wipe(expected);
            }
        } finally {
            CryptoSupport.wipe(actual);
        }
    }

    private static byte[] encryptChunk(byte[] dek, byte[] nonce, byte[] aad, byte[] plain,
            int length) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(dek, "AES"),
                new GCMParameterSpec(RecoveryEnvelopeCodec.TAG_BITS, nonce));
        cipher.updateAAD(aad);
        return cipher.doFinal(plain, 0, length);
    }

    private static BackupCryptoException invalid(String message) {
        return new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT, message);
    }

    private static BackupCryptoException limit(String message) {
        return new BackupCryptoException(BackupCryptoException.Code.LIMIT_EXCEEDED, message);
    }
}
