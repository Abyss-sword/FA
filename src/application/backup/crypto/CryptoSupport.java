package application.backup.crypto;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 备份加密包的内部工具：随机数、哈希、十六进制/Base64、常量时间比较、原子写与权限收紧。
 *
 * <p>这些方法全部包内可见，不属于公开 API；异常只描述校验动作，不携带密钥材料。</p>
 */
final class CryptoSupport {

    static final int SECRET_KEY_BYTES = 32;
    static final int MAX_SMALL_BLOB_BYTES = 1_048_576;

    private static final Pattern WORKSPACE_ID = Pattern.compile("[A-Za-z0-9_-]{3,100}");
    private static final Pattern BACKUP_ID = Pattern.compile("[A-Za-z0-9._:-]{1,160}");
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private CryptoSupport() {
    }

    static byte[] randomBytes(int length) {
        if (length < 1) {
            throw new IllegalArgumentException("随机字节长度无效");
        }
        byte[] bytes = new byte[length];
        new SecureRandom().nextBytes(bytes);
        return bytes;
    }

    static void wipe(byte[] bytes) {
        if (bytes != null) {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    static void wipe(byte[] bytes, int offset, int length) {
        if (bytes == null || length <= 0) {
            return;
        }
        if (offset < 0 || offset + length > bytes.length) {
            throw new IllegalArgumentException("清零范围无效");
        }
        Arrays.fill(bytes, offset, offset + length, (byte) 0);
    }

    static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用");
        }
    }

    static byte[] sha256(byte[] data) {
        if (data == null) {
            throw new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT,
                    "哈希输入为空");
        }
        return newSha256().digest(data);
    }

    static String sha256Hex(byte[] data) {
        return hex(sha256(data));
    }

    static String sha256Hex(Path file) throws IOException {
        MessageDigest digest = newSha256();
        byte[] buffer = new byte[64 * 1024];
        try (InputStream in = Files.newInputStream(file)) {
            int read;
            while ((read = in.read(buffer)) >= 0) {
                if (read > 0) {
                    digest.update(buffer, 0, read);
                }
            }
        } finally {
            wipe(buffer);
        }
        return hex(digest.digest());
    }

    static String hex(byte[] bytes) {
        if (bytes == null) {
            throw new IllegalArgumentException("十六进制输入为空");
        }
        char[] chars = new char[bytes.length * 2];
        for (int index = 0; index < bytes.length; index++) {
            int value = bytes[index] & 0xFF;
            chars[index * 2] = HEX[value >>> 4];
            chars[index * 2 + 1] = HEX[value & 0x0F];
        }
        return new String(chars);
    }

    static boolean isLowerHex64(String value) {
        return isLowerHex(value, 32);
    }

    static boolean isLowerHex(String value, int bytes) {
        if (value == null || value.length() != bytes * 2) {
            return false;
        }
        for (int index = 0; index < value.length(); index++) {
            char c = value.charAt(index);
            if ((c < '0' || c > '9') && (c < 'a' || c > 'f')) {
                return false;
            }
        }
        return true;
    }

    /** 严格解码固定长度的小写十六进制；失败统一按给定错误分类抛出。 */
    static byte[] decodeHex(String value, int expectedBytes, BackupCryptoException.Code code,
            String field) {
        if (!isLowerHex(value, expectedBytes)) {
            throw new BackupCryptoException(code, field + " 不是合法的十六进制");
        }
        byte[] out = new byte[expectedBytes];
        for (int index = 0; index < expectedBytes; index++) {
            int high = Character.digit(value.charAt(index * 2), 16);
            int low = Character.digit(value.charAt(index * 2 + 1), 16);
            out[index] = (byte) ((high << 4) | low);
        }
        return out;
    }

    static String base64(byte[] bytes) {
        if (bytes == null) {
            throw new IllegalArgumentException("Base64 输入为空");
        }
        return Base64.getEncoder().encodeToString(bytes);
    }

    /** 严格解码 Base64 并检查字节数范围；失败统一按给定错误分类抛出。 */
    static byte[] decodeBase64(String value, BackupCryptoException.Code code, String field,
            int minBytes, int maxBytes) {
        if (value == null) {
            throw new BackupCryptoException(code, field + " 缺失");
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException e) {
            throw new BackupCryptoException(code, field + " 不是合法的 Base64");
        }
        if (decoded.length < minBytes || decoded.length > maxBytes) {
            wipe(decoded);
            throw new BackupCryptoException(code, field + " 长度无效");
        }
        return decoded;
    }

    static boolean constantTimeEquals(byte[] left, byte[] right) {
        if (left == null || right == null || left.length != right.length) {
            return false;
        }
        int diff = 0;
        for (int index = 0; index < left.length; index++) {
            diff |= (left[index] ^ right[index]) & 0xFF;
        }
        return diff == 0;
    }

    static boolean isValidWorkspaceId(String value) {
        return value != null && WORKSPACE_ID.matcher(value).matches();
    }

    static void requireWorkspaceId(String value) {
        if (!isValidWorkspaceId(value)) {
            throw new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT,
                    "工作区标识不合法");
        }
    }

    static boolean isValidBackupId(String value) {
        return value != null && BACKUP_ID.matcher(value).matches();
    }

    static void requireBackupId(String value) {
        if (!isValidBackupId(value)) {
            throw new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT,
                    "备份标识不合法");
        }
    }

    static int readFully(InputStream in, byte[] buffer, int length) throws IOException {
        int offset = 0;
        while (offset < length) {
            int read = in.read(buffer, offset, length - offset);
            if (read < 0) {
                break;
            }
            if (read == 0) {
                continue;
            }
            offset += read;
        }
        return offset;
    }

    static void writeFully(FileChannel channel, byte[] bytes) throws IOException {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        while (buffer.hasRemaining()) {
            channel.write(buffer);
        }
    }

    static void moveReplacing(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            // 同目录本地文件系统通常支持原子 rename；不支持时仍保持“先写临时文件再替换”。
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * 写临时文件 + fsync + 原子 move。
     *
     * @param replace true 表示允许替换已有目标；false 时由调用方在锁内先确认目标不存在
     */
    static void writeAtomically(Path target, byte[] data, boolean replace) throws IOException {
        Path directory = target.getParent();
        Files.createDirectories(directory);
        restrictDirectory(directory);
        Path temp = Files.createTempFile(directory, ".fa-backup-key-", ".tmp");
        boolean moved = false;
        try {
            restrictFile(temp);
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                writeFully(channel, data);
                channel.force(true);
            }
            if (replace) {
                moveReplacing(temp, target);
            } else {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
            }
            moved = true;
            restrictFile(target);
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // 临时文件只含保护器密文；清理失败不影响失败闭合
                }
            }
        }
    }

    /** 尽力收紧目录权限（POSIX 700，Windows ACL 当前用户）；失败静默跳过。 */
    static void restrictDirectory(Path directory) {
        try {
            PosixFileAttributeView posix = Files.getFileAttributeView(directory,
                    PosixFileAttributeView.class);
            if (posix != null) {
                posix.setPermissions(PosixFilePermissions.fromString("rwx------"));
                return;
            }
        } catch (IOException | RuntimeException ignored) {
            // 继续尝试 Windows ACL；两者都失败也不影响加密本身
        }
        restrictAcl(directory, true);
    }

    /** 尽力收紧文件权限（POSIX 600，Windows ACL 当前用户）；失败静默跳过。 */
    static void restrictFile(Path file) {
        try {
            PosixFileAttributeView posix = Files.getFileAttributeView(file,
                    PosixFileAttributeView.class);
            if (posix != null) {
                posix.setPermissions(PosixFilePermissions.fromString("rw-------"));
                return;
            }
        } catch (IOException | RuntimeException ignored) {
            // 继续尝试 Windows ACL
        }
        restrictAcl(file, false);
    }

    private static void restrictAcl(Path path, boolean directory) {
        try {
            AclFileAttributeView view = Files.getFileAttributeView(path,
                    AclFileAttributeView.class);
            if (view == null) {
                return;
            }
            UserPrincipal user = currentUser(path);
            AclEntry.Builder builder = AclEntry.newBuilder()
                    .setType(AclEntryType.ALLOW)
                    .setPrincipal(user)
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class));
            if (directory) {
                builder.setFlags(AclEntryFlag.DIRECTORY_INHERIT, AclEntryFlag.FILE_INHERIT);
            }
            view.setAcl(List.of(builder.build()));
        } catch (IOException | RuntimeException ignored) {
            // ACL 是纵深防御；失败不影响保护器密文的机密性
        }
    }

    private static UserPrincipal currentUser(Path path) throws IOException {
        String userName = System.getProperty("user.name", "");
        if (!userName.isBlank()) {
            try {
                return FileSystems.getDefault().getUserPrincipalLookupService()
                        .lookupPrincipalByName(userName);
            } catch (IOException | RuntimeException ignored) {
                // 回退到文件 owner
            }
        }
        return Files.getOwner(path);
    }
}
