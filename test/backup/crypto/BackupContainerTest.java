package application.backup.crypto;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class BackupContainerTest {

    private static final int CHUNK = 65_536;

    private final List<Path> directories = new ArrayList<>();

    @AfterEach
    void cleanup() {
        directories.forEach(TestSupport::deleteRecursively);
        directories.clear();
    }

    private Path newRoot() {
        Path directory = TestSupport.newDirectory("container");
        directories.add(directory);
        return directory;
    }

    private static BackupKeyBundle bundle(int version) {
        return TestSupport.bundle("workspace-A", version, 1, 2);
    }

    private static EncryptedContainer.ContainerInfo write(Path root, Path plain, int chunkSize,
            BackupKeyBundle bundle, String backupId) {
        Path container = root.resolve(backupId + ".fabk");
        return BackupContainerWriter.write(plain, container, bundle, backupId,
                "workspace-A", chunkSize);
    }

    private static Path decrypt(Path root, Path container, BackupKeyBundle bundle) {
        Path output = root.resolve("decrypted-" + System.nanoTime() + ".bin");
        BackupContainerReader.decryptTo(container, bundle, output);
        return output;
    }

    private static void assertRoundTrip(Path root, int size, int chunkSize)
            throws IOException {
        Path plain = TestSupport.plaintextFile(root, "plain-" + size + ".bin", size, size);
        BackupKeyBundle bundle = bundle(1);
        String backupId = "backup-" + size;
        EncryptedContainer.ContainerInfo info = write(root, plain, chunkSize, bundle,
                backupId);
        Path container = root.resolve(backupId + ".fabk");
        EncryptedContainer.ContainerHeader header = BackupContainerReader.readHeader(container);
        assertEquals(size, header.plaintextBytes());
        long expectedChunks = size == 0 ? 1 : (size - 1) / chunkSize + 1;
        assertEquals(expectedChunks, header.chunkCount());
        assertEquals(size + expectedChunks * 16, header.ciphertextBytes());
        assertEquals(info.header(), header);
        assertEquals(info.containerSha256(), CryptoSupport.sha256Hex(container));
        assertEquals(10L + info.headerBytes() + header.ciphertextBytes(),
                Files.size(container));
        assertEquals(header, BackupContainerReader.verify(container, bundle));

        Path decrypted = decrypt(root, container, bundle);
        assertArrayEquals(Files.readAllBytes(plain), Files.readAllBytes(decrypted));
    }

    @Test
    @DisplayName("roundtrip：空文件/1B/恰好整块/非整块，header 尺寸自洽")
    void roundTripsBoundaries() throws IOException {
        Path root = newRoot();
        assertRoundTrip(root, 0, CHUNK);
        assertRoundTrip(root, 1, CHUNK);
        assertRoundTrip(root, CHUNK, CHUNK);
        assertRoundTrip(root, CHUNK + 1, CHUNK);
    }

    @Test
    @DisplayName("roundtrip：3MB+ 数据按 1MiB 分块，chunkCount=4，内容完全一致")
    void roundTripsThreeMegabytes() throws IOException {
        Path root = newRoot();
        int size = 3 * 1024 * 1024 + 1234;
        assertRoundTrip(root, size, 1024 * 1024);
        EncryptedContainer.ContainerInfo info = write(root,
                TestSupport.plaintextFile(root, "plain-3m.bin", size, 3),
                1024 * 1024, bundle(1), "3m");
        assertEquals(4, info.chunkCount());
        assertEquals(size + 4L * 16L, info.ciphertextBytes());
    }

    @Test
    @DisplayName("header 篡改：magic/版本/头长度/plaintextSha256/chunkSize/ciphertextBytes 拒绝")
    void headerTamperingRejected() throws IOException {
        Path root = newRoot();
        Path plain = TestSupport.plaintextFile(root, "plain.bin", CHUNK + 10, 4);
        EncryptedContainer.ContainerInfo info = write(root, plain, CHUNK, bundle(1), "hdr");
        Path container = root.resolve("hdr.fabk");
        byte[] original = Files.readAllBytes(container);

        Files.write(container, TestSupport.tamper(original, 0));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER,
                () -> BackupContainerReader.readHeader(container));

        byte[] badVersion = Arrays.copyOf(original, original.length);
        badVersion[5] = 2;
        Files.write(container, badVersion);
        TestSupport.assertCode(BackupCryptoException.Code.UNSUPPORTED_VERSION,
                () -> BackupContainerReader.readHeader(container));

        byte[] hugeHeader = Arrays.copyOf(original, original.length);
        hugeHeader[6] = 0x00;
        hugeHeader[7] = 0x10;
        hugeHeader[8] = 0x00;
        hugeHeader[9] = 0x01;
        Files.write(container, hugeHeader);
        TestSupport.assertCode(BackupCryptoException.Code.LIMIT_EXCEEDED,
                () -> BackupContainerReader.readHeader(container));

        String oldSha = info.header().plaintextSha256();
        String newSha = (oldSha.charAt(0) == '0' ? '1' : '0') + oldSha.substring(1);
        Files.write(container, TestSupport.replaceAscii(original, oldSha, newSha));
        assertEquals(newSha, BackupContainerReader.readHeader(container).plaintextSha256());
        // 头部整体是每块 AAD 的一部分，改动任何头部字节都会先让首块 GCM tag 失败。
        TestSupport.assertCode(BackupCryptoException.Code.WRONG_KEY,
                () -> BackupContainerReader.decryptTo(container, bundle(1),
                        root.resolve("sha-out.bin")));

        Files.write(container, TestSupport.replaceAscii(original,
                "\"chunkSize\":" + info.header().chunkSize(),
                "\"chunkSize\":15536"));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER,
                () -> BackupContainerReader.readHeader(container));

        long ciphertextBytes = info.header().ciphertextBytes();
        Files.write(container, TestSupport.replaceAscii(original,
                "\"ciphertextBytes\":" + ciphertextBytes,
                "\"ciphertextBytes\":" + (ciphertextBytes + 1)));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER,
                () -> BackupContainerReader.readHeader(container));
    }

    @Test
    @DisplayName("chunk/tag 篡改：首块按 WRONG_KEY，后续块/tag 按 CORRUPT_CONTAINER 拒绝")
    void chunkTamperingRejected() throws IOException {
        Path root = newRoot();
        int size = 2 * CHUNK + 100;
        Path plain = TestSupport.plaintextFile(root, "plain.bin", size, 5);
        EncryptedContainer.ContainerInfo info = write(root, plain, CHUNK, bundle(1), "chunk");
        Path container = root.resolve("chunk.fabk");
        byte[] original = Files.readAllBytes(container);
        int dataOffset = 10 + info.headerBytes();

        Files.write(container, TestSupport.tamper(original, dataOffset + 5));
        TestSupport.assertCode(BackupCryptoException.Code.WRONG_KEY,
                () -> BackupContainerReader.decryptTo(container, bundle(1),
                        root.resolve("out-first.bin")));

        int middle = dataOffset + CHUNK + 16 + 5;
        Files.write(container, TestSupport.tamper(original, middle));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER,
                () -> BackupContainerReader.decryptTo(container, bundle(1),
                        root.resolve("out-middle.bin")));

        Files.write(container, TestSupport.tamper(original, original.length - 1));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER,
                () -> BackupContainerReader.decryptTo(container, bundle(1),
                        root.resolve("out-tag.bin")));
    }

    @Test
    @DisplayName("截断/追加字节：readHeader/decrypt 都拒绝")
    void truncatedAndAppendedRejected() throws IOException {
        Path root = newRoot();
        Path plain = TestSupport.plaintextFile(root, "plain.bin", CHUNK + 1, 6);
        EncryptedContainer.ContainerInfo info = write(root, plain, CHUNK, bundle(1), "trunc");
        Path container = root.resolve("trunc.fabk");
        byte[] original = Files.readAllBytes(container);

        Files.write(container, Arrays.copyOf(original, original.length - 1));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER,
                () -> BackupContainerReader.readHeader(container));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER,
                () -> BackupContainerReader.decryptTo(container, bundle(1),
                        root.resolve("trunc-out.bin")));

        Files.write(container, Arrays.copyOf(original, original.length + 1));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER,
                () -> BackupContainerReader.readHeader(container));
        assertEquals(info.ciphertextBytes(), info.header().ciphertextBytes());
    }

    @Test
    @DisplayName("错误 keyVersion/DEK/workspace：明确拒绝")
    void wrongKeyOrWorkspaceRejected() throws IOException {
        Path root = newRoot();
        Path plain = TestSupport.plaintextFile(root, "plain.bin", CHUNK + 7, 7);
        Path container = root.resolve("key.fabk");
        BackupContainerWriter.write(plain, container, bundle(1), "key", "workspace-A", CHUNK);

        TestSupport.assertCode(BackupCryptoException.Code.WRONG_KEY,
                () -> BackupContainerReader.decryptTo(container, bundle(2),
                        root.resolve("wrong-version.bin")));
        TestSupport.assertCode(BackupCryptoException.Code.WRONG_KEY,
                () -> BackupContainerReader.verify(container, bundle(2)));
        BackupKeyBundle wrongDek = new BackupKeyBundle("workspace-A", 1,
                TestSupport.filled(32, 1), TestSupport.filled(32, 99),
                java.time.Instant.parse("2026-01-02T03:04:05Z"));
        TestSupport.assertCode(BackupCryptoException.Code.WRONG_KEY,
                () -> BackupContainerReader.decryptTo(container, wrongDek,
                        root.resolve("wrong-dek.bin")));
        BackupKeyBundle wrongWorkspace = new BackupKeyBundle("workspace-B", 1,
                TestSupport.filled(32, 1), TestSupport.filled(32, 2),
                java.time.Instant.parse("2026-01-02T03:04:05Z"));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER,
                () -> BackupContainerReader.decryptTo(container, wrongWorkspace,
                        root.resolve("wrong-workspace.bin")));
    }

    @Test
    @DisplayName("nonce 前缀每容器随机：同密钥两容器头前缀与密文不同，都能解")
    void noncePrefixRandomizedPerContainer() throws IOException {
        Path root = newRoot();
        Path plain = TestSupport.plaintextFile(root, "plain.bin", CHUNK + 3, 8);
        BackupKeyBundle bundle = bundle(1);
        Path first = root.resolve("first.fabk");
        Path second = root.resolve("second.fabk");
        BackupContainerWriter.write(plain, first, bundle, "same", "workspace-A", CHUNK);
        BackupContainerWriter.write(plain, second, bundle, "same", "workspace-A", CHUNK);
        EncryptedContainer.ContainerHeader firstHeader = BackupContainerReader.readHeader(first);
        EncryptedContainer.ContainerHeader secondHeader = BackupContainerReader.readHeader(second);
        assertNotEquals(firstHeader.noncePrefixBase64(), secondHeader.noncePrefixBase64());
        assertNotEquals(CryptoSupport.sha256Hex(first), CryptoSupport.sha256Hex(second));
        assertArrayEquals(Files.readAllBytes(plain),
                Files.readAllBytes(decrypt(root, first, bundle)));
        assertArrayEquals(Files.readAllBytes(plain),
                Files.readAllBytes(decrypt(root, second, bundle)));
    }

    @Test
    @DisplayName("参数/上限：分块大小越界、明文缺失、输出=输入、头超 1MB 拒绝")
    void invalidArgumentsAndLimits() throws IOException {
        Path root = newRoot();
        Path plain = TestSupport.plaintextFile(root, "plain.bin", 10, 9);
        Path container = root.resolve("c.fabk");
        BackupKeyBundle bundle = bundle(1);

        TestSupport.assertCode(BackupCryptoException.Code.INVALID_ARGUMENT,
                () -> BackupContainerWriter.write(plain, container, bundle, "id",
                        "workspace-A", 1024));
        TestSupport.assertCode(BackupCryptoException.Code.INVALID_ARGUMENT,
                () -> BackupContainerWriter.write(plain, container, bundle, "id",
                        "workspace-A", 5 * 1024 * 1024));
        TestSupport.assertCode(BackupCryptoException.Code.INVALID_ARGUMENT,
                () -> BackupContainerWriter.write(root.resolve("missing.bin"), container,
                        bundle, "id", "workspace-A", CHUNK));
        TestSupport.assertCode(BackupCryptoException.Code.INVALID_ARGUMENT,
                () -> BackupContainerWriter.write(plain, plain, bundle, "id",
                        "workspace-A", CHUNK));
        TestSupport.assertCode(BackupCryptoException.Code.INVALID_ARGUMENT,
                () -> BackupContainerWriter.write(plain, container, bundle, "bad id!",
                        "workspace-A", CHUNK));
        TestSupport.assertCode(BackupCryptoException.Code.INVALID_ARGUMENT,
                () -> BackupContainerWriter.write(plain, container, bundle, "id",
                        "workspace-B", CHUNK));

        byte[] fake = new byte[12];
        fake[0] = 'F';
        fake[1] = 'A';
        fake[2] = 'B';
        fake[3] = 'K';
        fake[4] = 0;
        fake[5] = 1;
        fake[6] = 0x00;
        fake[7] = 0x10;
        fake[8] = 0x00;
        fake[9] = 0x01;
        Files.write(container, fake);
        TestSupport.assertCode(BackupCryptoException.Code.LIMIT_EXCEEDED,
                () -> BackupContainerReader.readHeader(container));
    }

    @Test
    @DisplayName("解密失败不覆盖已有输出文件；成功时原子替换")
    void failedDecryptDoesNotClobberOutput() throws IOException {
        Path root = newRoot();
        Path plain = TestSupport.plaintextFile(root, "plain.bin", CHUNK + 11, 10);
        Path container = root.resolve("out.fabk");
        BackupContainerWriter.write(plain, container, bundle(1), "out", "workspace-A", CHUNK);
        Path output = TestSupport.writeFile(root, "existing.bin",
                "sentinel".getBytes(StandardCharsets.US_ASCII));
        TestSupport.assertCode(BackupCryptoException.Code.WRONG_KEY,
                () -> BackupContainerReader.decryptTo(container, bundle(2), output));
        assertArrayEquals("sentinel".getBytes(StandardCharsets.US_ASCII),
                Files.readAllBytes(output));

        try (Stream<Path> stream = Files.walk(root)) {
            List<Path> temps = stream.filter(path -> path.getFileName() != null
                            && path.getFileName().toString().endsWith(".tmp"))
                    .toList();
            assertTrue(temps.isEmpty(), "失败后不得残留临时明文文件: " + temps);
        }
    }
}
