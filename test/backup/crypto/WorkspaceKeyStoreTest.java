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
import java.util.Base64;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class WorkspaceKeyStoreTest {

    private final List<Path> directories = new ArrayList<>();

    @AfterEach
    void cleanup() {
        directories.forEach(TestSupport::deleteRecursively);
        directories.clear();
    }

    private Path newRoot() {
        Path directory = TestSupport.newDirectory("keystore");
        directories.add(directory);
        return directory;
    }

    private static WorkspaceKeyStore store(Path root, TestSupport.FakeKeyProtector protector) {
        return new WorkspaceKeyStore(root, "workspace-A", protector);
    }

    @Test
    @DisplayName("初始化/读取/轮换：旧版本仍可读，WMK 稳定、DEK 变化，明文不落盘")
    void initializeReadRotateAndNoPlaintextOnDisk() throws IOException {
        Path root = newRoot();
        TestSupport.FakeKeyProtector protector = new TestSupport.FakeKeyProtector();
        WorkspaceKeyStore store = store(root, protector);

        assertFalse(store.hasKey());
        TestSupport.assertCode(BackupCryptoException.Code.NO_KEY, store::current);
        TestSupport.assertCode(BackupCryptoException.Code.NO_KEY, store::currentKeyVersion);

        BackupKeyBundle version1 = store.initialize();
        assertEquals("workspace-A", version1.workspaceId());
        assertEquals(1, version1.keyVersion());
        assertEquals(32, version1.copyWmk().length);
        assertEquals(32, version1.copyDek().length);
        assertTrue(store.hasKey());
        assertEquals(1, store.currentKeyVersion());

        BackupKeyBundle loaded = store.current();
        assertArrayEquals(version1.copyWmk(), loaded.copyWmk());
        assertArrayEquals(version1.copyDek(), loaded.copyDek());
        assertArrayEquals(version1.copyDek(), store.forVersion(1).copyDek());

        byte[] wmk = version1.copyWmk();
        byte[] dek1 = version1.copyDek();
        BackupKeyBundle version2 = store.rotate();
        assertEquals(2, version2.keyVersion());
        assertArrayEquals(wmk, version2.copyWmk(), "轮换必须保留 WMK");
        assertFalse(Arrays.equals(dek1, version2.copyDek()), "轮换必须生成新 DEK");
        assertEquals(2, store.currentKeyVersion());
        assertArrayEquals(dek1, store.forVersion(1).copyDek(), "旧版本 DEK 必须保留可读");
        assertArrayEquals(version2.copyDek(), store.current().copyDek());

        BackupKeyBundle version3 = store.rotate();
        assertEquals(3, version3.keyVersion());
        assertArrayEquals(dek1, store.forVersion(1).copyDek());
        assertArrayEquals(version2.copyDek(), store.forVersion(2).copyDek());
        assertArrayEquals(version3.copyDek(), store.current().copyDek());
        assertArrayEquals(wmk, store.current().copyWmk());

        byte[] file = Files.readAllBytes(store.keyFile());
        assertTrue(file.length > 12);
        assertEquals("FABK-KS1", new String(file, 0, 8, StandardCharsets.US_ASCII));
        String latin = new String(file, StandardCharsets.ISO_8859_1);
        assertFalse(latin.contains("\"format\""), "明文 JSON 不得落盘");
        assertFalse(latin.contains("\"workspaceId\""), "明文工作区字段不得落盘");
        assertFalse(latin.contains(Base64.getEncoder().encodeToString(wmk)),
                "WMK 的 Base64 不得出现在文件中");
        assertFalse(latin.contains(Base64.getEncoder().encodeToString(dek1)),
                "DEK 的 Base64 不得出现在文件中");

        TestSupport.assertCode(BackupCryptoException.Code.INVALID_ARGUMENT, store::initialize);
        TestSupport.assertCode(BackupCryptoException.Code.NO_KEY, () -> store.forVersion(99));
        TestSupport.assertCode(BackupCryptoException.Code.INVALID_ARGUMENT,
                () -> store.forVersion(0));
    }

    @Test
    @DisplayName("损坏文件：magic/长度/截断/保护器解密失败均拒绝且不静默重建")
    void corruptedFilesAreRejected() throws IOException {
        Path root = newRoot();
        TestSupport.FakeKeyProtector protector = new TestSupport.FakeKeyProtector();
        WorkspaceKeyStore store = store(root, protector);
        store.initialize();
        byte[] original = Files.readAllBytes(store.keyFile());

        Files.write(store.keyFile(), TestSupport.tamper(original, 0));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER, store::current);
        TestSupport.assertCode(BackupCryptoException.Code.INVALID_ARGUMENT, store::initialize);

        Files.write(store.keyFile(), Arrays.copyOf(original, original.length - 1));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER, store::current);

        Files.write(store.keyFile(), Arrays.copyOf(original, original.length + 1));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER, store::current);

        byte[] badLength = Arrays.copyOf(original, original.length);
        badLength[11] = (byte) 0x7F;
        Files.write(store.keyFile(), badLength);
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER, store::current);

        Files.write(store.keyFile(), original);
        protector.failUnprotect = true;
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER, store::current);
    }

    @Test
    @DisplayName("密文解出的 JSON 工作区不匹配/格式错误：按 CORRUPT_CONTAINER 拒绝")
    void payloadWorkspaceMismatchIsRejected() {
        Path root = newRoot();
        TestSupport.FakeKeyProtector protector = new TestSupport.FakeKeyProtector();
        WorkspaceKeyStore store = store(root, protector);
        String base64 = Base64.getEncoder().encodeToString(TestSupport.filled(32, 7));
        String mismatch = "{\"format\":\"FABK-KS1\",\"workspaceId\":\"workspace-B\","
                + "\"currentKeyVersion\":1,\"keys\":[{\"keyVersion\":1,"
                + "\"workspaceMasterKey\":\"" + base64 + "\",\"backupDek\":\""
                + base64 + "\",\"createdAt\":\"2026-01-01T00:00:00Z\"}]}";
        byte[] framed = TestSupport.frameKeys(protector.protect(TestSupport.json(mismatch)));
        try {
            Files.createDirectories(store.keyFile().getParent());
            Files.write(store.keyFile(), framed);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER, store::current);
    }

    @Test
    @DisplayName("非法 workspaceId/空 protector 在构造期拒绝，不产生文件")
    void invalidArgumentsAreRejected() {
        Path root = newRoot();
        TestSupport.FakeKeyProtector protector = new TestSupport.FakeKeyProtector();
        List<String> invalidIds = List.of("ab", "", "a".repeat(101), "bad space",
                "../evil", "a/b", "中文工作区");
        for (String invalid : invalidIds) {
            TestSupport.assertCode(BackupCryptoException.Code.INVALID_ARGUMENT,
                    () -> new WorkspaceKeyStore(root, invalid, protector));
        }
        TestSupport.assertCode(BackupCryptoException.Code.INVALID_ARGUMENT,
                () -> new WorkspaceKeyStore(null, "workspace-A", protector));
        TestSupport.assertCode(BackupCryptoException.Code.INVALID_ARGUMENT,
                () -> new WorkspaceKeyStore(root, "workspace-A", null));
        assertFalse(Files.exists(root.resolve("backup-keys")));
    }

    @Test
    @DisplayName("保护器不可用：初始化/读取失败闭合，文件仍存在但不返回明文")
    void unavailableProtectorFailsClosed() {
        Path root = newRoot();
        TestSupport.FakeKeyProtector unavailable = new TestSupport.FakeKeyProtector();
        unavailable.available = false;
        WorkspaceKeyStore store = store(root, unavailable);
        TestSupport.assertCode(BackupCryptoException.Code.KEY_STORE_UNAVAILABLE,
                store::initialize);
        assertFalse(store.hasKey());

        TestSupport.FakeKeyProtector protector = new TestSupport.FakeKeyProtector();
        WorkspaceKeyStore usable = store(root, protector);
        usable.initialize();
        protector.available = false;
        TestSupport.assertCode(BackupCryptoException.Code.KEY_STORE_UNAVAILABLE,
                usable::current);
        assertTrue(usable.hasKey());
        usable.deleteAll();
        assertFalse(usable.hasKey());
    }

    @Test
    @DisplayName("原子写/删除：无临时文件残留；deleteAll 后返回 NO_KEY")
    void atomicWriteAndDelete() throws IOException {
        Path root = newRoot();
        TestSupport.FakeKeyProtector protector = new TestSupport.FakeKeyProtector();
        WorkspaceKeyStore store = store(root, protector);
        store.initialize();
        store.rotate();
        store.rotate();
        try (Stream<Path> stream = Files.walk(root)) {
            List<Path> leftovers = stream.filter(path -> path.getFileName() != null
                            && path.getFileName().toString().endsWith(".tmp"))
                    .toList();
            assertTrue(leftovers.isEmpty(), "不得残留临时文件: " + leftovers);
        }
        store.deleteAll();
        assertFalse(store.hasKey());
        TestSupport.assertCode(BackupCryptoException.Code.NO_KEY, store::current);
        assertNotEquals(null, store.keyFile().getParent());
    }
}
