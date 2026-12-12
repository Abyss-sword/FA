package application.backup.crypto;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestOutputStream;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Map;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 加密备份容器读取器：严格头部校验 + 流式分块解密 + 明文字节哈希终检。
 *
 * <p>安全边界：</p>
 * <ul>
 *   <li>只把头部（≤1 MiB）读进内存；密文按 chunkSize 流式读取，单块缓冲 ≤4 MiB + tag。</li>
 *   <li>头部 magic/版本/长度/字段范围/密文长度必须全部自洽，否则拒绝；截断、追加、
 *       块长异常都抛 {@code CORRUPT_CONTAINER}。</li>
 *   <li>GCM tag 失败时第 1 块按 WRONG_KEY 处理（错误 DEK 必然先失败在第一块），后续块按
 *       CORRUPT_CONTAINER 处理；消息不透露具体偏移/字节。</li>
 *   <li>输出先写临时文件，明文字节 SHA-256 与头部一致后才原子 move；失败时删除临时文件。</li>
 * </ul>
 */
public final class BackupContainerReader {

    private BackupContainerReader() {
    }

    /** 读取并严格校验头部；不读取密文。 */
    public static EncryptedContainer.ContainerHeader readHeader(Path container) {
        return readParsed(container).header;
    }

    /**
     * 解密到输出文件。
     *
     * @return 校验通过的容器头
     * @throws BackupCryptoException 头部/容器损坏（CORRUPT_CONTAINER）、密钥版本不匹配
     *         （WRONG_KEY）或工作区不匹配（CORRUPT_CONTAINER）
     */
    public static EncryptedContainer.ContainerHeader decryptTo(Path container,
            BackupKeyBundle bundle, Path output) {
        if (bundle == null || output == null) {
            throw invalid("密钥束或输出路径为空");
        }
        Path input = container == null ? null : container.toAbsolutePath().normalize();
        if (input == null || !Files.isRegularFile(input)) {
            throw invalid("备份容器不是普通文件");
        }
        Path target = output.toAbsolutePath().normalize();
        if (input.equals(target)) {
            throw invalid("输出路径不能与容器相同");
        }
        ParsedHeader parsed = readParsed(input);
        EncryptedContainer.ContainerHeader header = parsed.header;
        requireBundleMatches(header, bundle);

        byte[] headerHash = null;
        byte[] dek = null;
        byte[] ciphertextChunk = new byte[header.chunkSize() + EncryptedContainer.TAG_BYTES];
        boolean moved = false;
        Path temp = null;
        try {
            headerHash = CryptoSupport.sha256(parsed.headerJson);
            dek = bundle.copyDek();
            Files.createDirectories(target.getParent());
            temp = Files.createTempFile(target.getParent(), ".fa-backup-plain-", ".tmp");
            CryptoSupport.restrictFile(temp);
            MessageDigest plainDigest = CryptoSupport.newSha256();
            try (FileChannel channel = FileChannel.open(input, StandardOpenOption.READ);
                    InputStream raw = new BufferedInputStream(
                            Channels.newInputStream(channel), 64 * 1024);
                    FileChannel outputChannel = FileChannel.open(temp,
                            StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
                    OutputStream outputStream = Channels.newOutputStream(outputChannel);
                    DigestOutputStream out = new DigestOutputStream(
                            new BufferedOutputStream(outputStream, 64 * 1024), plainDigest)) {
                channel.position(parsed.dataOffset);
                for (int index = 0; index < header.chunkCount(); index++) {
                    int plainLength = index == header.chunkCount() - 1
                            ? (int) (header.plaintextBytes() - (long) index * header.chunkSize())
                            : header.chunkSize();
                    int cipherLength = plainLength + EncryptedContainer.TAG_BYTES;
                    int read = CryptoSupport.readFully(raw, ciphertextChunk, cipherLength);
                    if (read != cipherLength) {
                        throw corrupt("备份容器密文被截断");
                    }
                    byte[] nonce = EncryptedContainer.chunkNonce(
                            CryptoSupport.decodeBase64(header.noncePrefixBase64(),
                                    BackupCryptoException.Code.CORRUPT_CONTAINER,
                                    "noncePrefix", EncryptedContainer.NONCE_PREFIX_BYTES,
                                    EncryptedContainer.NONCE_PREFIX_BYTES),
                            index);
                    byte[] aad = EncryptedContainer.chunkAad(headerHash, index);
                    byte[] plain;
                    try {
                        plain = decryptChunk(dek, nonce, aad, ciphertextChunk, cipherLength);
                    } catch (AEADBadTagException e) {
                        throw new BackupCryptoException(index == 0
                                ? BackupCryptoException.Code.WRONG_KEY
                                : BackupCryptoException.Code.CORRUPT_CONTAINER,
                                "备份容器认证失败");
                    } catch (GeneralSecurityException e) {
                        throw corrupt("备份容器分块解密失败");
                    }
                    try {
                        if (plain == null || plain.length != plainLength) {
                            throw corrupt("备份容器分块长度异常");
                        }
                        out.write(plain);
                    } finally {
                        CryptoSupport.wipe(nonce);
                        CryptoSupport.wipe(aad);
                        CryptoSupport.wipe(plain);
                        CryptoSupport.wipe(ciphertextChunk);
                    }
                }
                if (raw.read() != -1) {
                    throw corrupt("备份容器存在多余字节");
                }
                out.flush();
                outputChannel.force(true);
            }

            byte[] actual = plainDigest.digest();
            try {
                byte[] expected = CryptoSupport.decodeHex(header.plaintextSha256(), 32,
                        BackupCryptoException.Code.CORRUPT_CONTAINER, "plaintextSha256");
                try {
                    if (!CryptoSupport.constantTimeEquals(actual, expected)) {
                        throw corrupt("备份容器明文哈希不匹配");
                    }
                } finally {
                    CryptoSupport.wipe(expected);
                }
            } finally {
                CryptoSupport.wipe(actual);
            }
            CryptoSupport.moveReplacing(temp, target);
            moved = true;
            CryptoSupport.restrictFile(target);
            return header;
        } catch (BackupCryptoException e) {
            throw e;
        } catch (IOException e) {
            throw corrupt("读取或写入备份容器失败");
        } finally {
            CryptoSupport.wipe(headerHash);
            CryptoSupport.wipe(dek);
            CryptoSupport.wipe(ciphertextChunk);
            if (!moved && temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // 临时文件可能含部分明文：删除失败时仍不回退为成功；调用方可重试/清理
                }
            }
        }
    }

    /** 只校验头部与密钥束绑定（不读取/解密全部密文）；完整内容校验请用 decryptTo。 */
    public static EncryptedContainer.ContainerHeader verify(Path container,
            BackupKeyBundle bundle) {
        ParsedHeader parsed = readParsed(container);
        requireBundleMatches(parsed.header, bundle);
        return parsed.header;
    }

    private static ParsedHeader readParsed(Path container) {
        if (container == null) {
            throw invalid("容器路径为空");
        }
        Path file = container.toAbsolutePath().normalize();
        if (!Files.isRegularFile(file)) {
            throw invalid("备份容器不是普通文件");
        }
        long size;
        try {
            size = Files.size(file);
        } catch (IOException e) {
            throw corrupt("读取备份容器大小失败");
        }
        if (size > EncryptedContainer.CONTAINER_MAX_BYTES) {
            throw limit("备份容器超过大小上限");
        }
        if (size < EncryptedContainer.PREFIX_BYTES + 2L) {
            throw corrupt("备份容器长度不足");
        }
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            byte[] prefix = new byte[EncryptedContainer.PREFIX_BYTES];
            readFully(channel, ByteBuffer.wrap(prefix));
            if (prefix[0] != 'F' || prefix[1] != 'A' || prefix[2] != 'B' || prefix[3] != 'K') {
                throw corrupt("备份容器 magic 不匹配");
            }
            int version = ((prefix[4] & 0xFF) << 8) | (prefix[5] & 0xFF);
            if (version != EncryptedContainer.CONTAINER_VERSION) {
                throw new BackupCryptoException(
                        BackupCryptoException.Code.UNSUPPORTED_VERSION,
                        "不支持的容器版本");
            }
            long headerLength = ((long) (prefix[6] & 0xFF) << 24)
                    | ((long) (prefix[7] & 0xFF) << 16)
                    | ((long) (prefix[8] & 0xFF) << 8)
                    | (prefix[9] & 0xFF);
            if (headerLength > EncryptedContainer.HEADER_MAX_BYTES) {
                throw limit("容器头超过大小上限");
            }
            if (headerLength < 2) {
                throw corrupt("容器头长度无效");
            }
            if (size < EncryptedContainer.PREFIX_BYTES + headerLength) {
                throw corrupt("备份容器头被截断");
            }
            byte[] headerJson = new byte[(int) headerLength];
            readFully(channel, ByteBuffer.wrap(headerJson));
            Map<String, Object> json = CryptoJson.parseObject(headerJson,
                    EncryptedContainer.HEADER_MAX_BYTES);
            EncryptedContainer.ContainerHeader header =
                    EncryptedContainer.ContainerHeader.fromJson(json);
            long actualCiphertext = size - EncryptedContainer.PREFIX_BYTES - headerLength;
            if (actualCiphertext != header.ciphertextBytes()) {
                throw corrupt("备份容器密文长度不一致");
            }
            return new ParsedHeader(header, headerJson,
                    EncryptedContainer.PREFIX_BYTES + headerLength);
        } catch (IOException e) {
            throw corrupt("读取备份容器失败");
        }
    }

    private static void readFully(FileChannel channel, ByteBuffer buffer) throws IOException {
        while (buffer.hasRemaining()) {
            int read = channel.read(buffer);
            if (read < 0) {
                throw new EOFException("unexpected end of container");
            }
        }
    }

    private static void requireBundleMatches(EncryptedContainer.ContainerHeader header,
            BackupKeyBundle bundle) {
        if (bundle == null) {
            throw invalid("密钥束为空");
        }
        if (!header.workspaceId().equals(bundle.workspaceId())) {
            throw corrupt("备份容器工作区与密钥束不匹配");
        }
        if (header.keyVersion() != bundle.keyVersion()) {
            throw new BackupCryptoException(BackupCryptoException.Code.WRONG_KEY,
                    "备份容器密钥版本与密钥束不匹配");
        }
    }

    private static byte[] decryptChunk(byte[] dek, byte[] nonce, byte[] aad,
            byte[] ciphertextChunk, int cipherLength) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(dek, "AES"),
                new GCMParameterSpec(RecoveryEnvelopeCodec.TAG_BITS, nonce));
        cipher.updateAAD(aad);
        return cipher.doFinal(ciphertextChunk, 0, cipherLength);
    }

    private static BackupCryptoException invalid(String message) {
        return new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT, message);
    }

    private static BackupCryptoException corrupt(String message) {
        return new BackupCryptoException(BackupCryptoException.Code.CORRUPT_CONTAINER, message);
    }

    private static BackupCryptoException limit(String message) {
        return new BackupCryptoException(BackupCryptoException.Code.LIMIT_EXCEEDED, message);
    }

    private record ParsedHeader(EncryptedContainer.ContainerHeader header,
            byte[] headerJson, long dataOffset) {
    }
}
