package application.backup.crypto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.function.Executable;

/** 备份加密测试的共用假实现/文件工具；不依赖真实 DPAPI 或网络。 */
final class TestSupport {

    static final String CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";

    private TestSupport() {
    }

    static Path newDirectory(String label) {
        try {
            Path base = Path.of(System.getProperty("user.dir"), "target", "test-data",
                    "backup-crypto");
            Path directory = base.resolve(label + "-" + UUID.randomUUID());
            Files.createDirectories(directory);
            return directory;
        } catch (IOException e) {
            throw new IllegalStateException("创建测试目录失败", e);
        }
    }

    static void deleteRecursively(Path directory) {
        if (directory == null || !Files.exists(directory)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(directory)) {
            List<Path> paths = new ArrayList<>(stream.sorted(Comparator.reverseOrder()).toList());
            for (Path path : paths) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 测试清理尽力而为
                }
            }
        } catch (IOException ignored) {
            // 同上
        }
    }

    static BackupKeyBundle bundle(String workspaceId, int keyVersion, int wmkSeed, int dekSeed) {
        return new BackupKeyBundle(workspaceId, keyVersion, filled(32, wmkSeed),
                filled(32, dekSeed), Instant.parse("2026-01-02T03:04:05Z"));
    }

    static byte[] filled(int length, int seed) {
        byte[] bytes = new byte[length];
        for (int index = 0; index < length; index++) {
            bytes[index] = (byte) (seed + index);
        }
        return bytes;
    }

    static Path writeFile(Path directory, String name, byte[] content) {
        try {
            Path file = directory.resolve(name);
            Files.write(file, content);
            return file;
        } catch (IOException e) {
            throw new IllegalStateException("写测试文件失败", e);
        }
    }

    static Path plaintextFile(Path directory, String name, int size, int seed) {
        byte[] data = new byte[size];
        for (int index = 0; index < size; index++) {
            data[index] = (byte) (seed * 31 + index * 17 + (index >>> 8));
        }
        return writeFile(directory, name, data);
    }

    static byte[] readAll(Path file) {
        try {
            return Files.readAllBytes(file);
        } catch (IOException e) {
            throw new IllegalStateException("读测试文件失败", e);
        }
    }

    static byte[] frameKeys(byte[] protectedPayload) {
        byte[] magic = WorkspaceKeyStore.FORMAT.getBytes(StandardCharsets.US_ASCII);
        byte[] out = new byte[12 + protectedPayload.length];
        System.arraycopy(magic, 0, out, 0, magic.length);
        out[8] = (byte) (protectedPayload.length >>> 24);
        out[9] = (byte) (protectedPayload.length >>> 16);
        out[10] = (byte) (protectedPayload.length >>> 8);
        out[11] = (byte) protectedPayload.length;
        System.arraycopy(protectedPayload, 0, out, 12, protectedPayload.length);
        return out;
    }

    static byte[] json(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    static String tamperBase64(String value) {
        byte[] decoded = Base64.getDecoder().decode(value);
        decoded[0] ^= 0x01;
        return Base64.getEncoder().encodeToString(decoded);
    }

    static byte[] tamper(byte[] data, int... offsets) {
        byte[] copy = Arrays.copyOf(data, data.length);
        for (int offset : offsets) {
            copy[offset] ^= 0x01;
        }
        return copy;
    }

    static byte[] replaceAscii(byte[] data, String oldText, String newText) {
        if (oldText.length() != newText.length()) {
            throw new IllegalArgumentException("替换文本必须等长");
        }
        byte[] oldBytes = oldText.getBytes(StandardCharsets.US_ASCII);
        byte[] newBytes = newText.getBytes(StandardCharsets.US_ASCII);
        byte[] copy = Arrays.copyOf(data, data.length);
        for (int index = 0; index <= copy.length - oldBytes.length; index++) {
            boolean match = true;
            for (int offset = 0; offset < oldBytes.length; offset++) {
                if (copy[index + offset] != oldBytes[offset]) {
                    match = false;
                    break;
                }
            }
            if (match) {
                System.arraycopy(newBytes, 0, copy, index, newBytes.length);
                return copy;
            }
        }
        throw new IllegalArgumentException("找不到要替换的文本");
    }

    static int crockfordValue(char c) {
        char upper = Character.toUpperCase(c);
        if (upper == 'I' || upper == 'L') {
            upper = '1';
        } else if (upper == 'O') {
            upper = '0';
        }
        return CROCKFORD.indexOf(upper);
    }

    static BackupCryptoException assertCode(BackupCryptoException.Code code,
            Executable action) {
        BackupCryptoException exception = assertThrows(BackupCryptoException.class, action);
        assertEquals(code, exception.code(), exception.getMessage());
        return exception;
    }

    /** 内存假保护器：可用性/失败可注入；密文做 XOR，便于断言明文不落盘。 */
    static final class FakeKeyProtector implements LocalKeyProtector {

        private static final byte[] MAGIC = "FAKE".getBytes(StandardCharsets.US_ASCII);
        volatile boolean available = true;
        volatile boolean failProtect;
        volatile boolean failUnprotect;
        int protectCalls;
        int unprotectCalls;

        @Override
        public boolean available() {
            return available;
        }

        @Override
        public String name() {
            return "test-fake";
        }

        @Override
        public byte[] protect(byte[] plaintext) {
            if (!available || failProtect) {
                throw new BackupCryptoException(
                        BackupCryptoException.Code.KEY_STORE_UNAVAILABLE,
                        "测试保护器不可用");
            }
            protectCalls++;
            byte[] out = new byte[MAGIC.length + plaintext.length];
            System.arraycopy(MAGIC, 0, out, 0, MAGIC.length);
            for (int index = 0; index < plaintext.length; index++) {
                out[MAGIC.length + index] = (byte) (plaintext[index] ^ 0x5A);
            }
            return out;
        }

        @Override
        public byte[] unprotect(byte[] blob) {
            if (!available || failUnprotect) {
                throw new BackupCryptoException(
                        BackupCryptoException.Code.KEY_STORE_UNAVAILABLE,
                        "测试保护器不可用");
            }
            unprotectCalls++;
            if (blob == null || blob.length < MAGIC.length) {
                throw new BackupCryptoException(
                        BackupCryptoException.Code.CORRUPT_CONTAINER,
                        "测试保护器密文损坏");
            }
            for (int index = 0; index < MAGIC.length; index++) {
                if (blob[index] != MAGIC[index]) {
                    throw new BackupCryptoException(
                            BackupCryptoException.Code.CORRUPT_CONTAINER,
                            "测试保护器密文损坏");
                }
            }
            byte[] out = new byte[blob.length - MAGIC.length];
            for (int index = 0; index < out.length; index++) {
                out[index] = (byte) (blob[MAGIC.length + index] ^ 0x5A);
            }
            return out;
        }
    }
}
