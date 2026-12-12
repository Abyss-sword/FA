package service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.StoragePaths;

/** M5-0：照片密钥恢复文件导出/导入，口令错误与不同密钥拒绝覆盖。 */
class PhotoKeyRecoveryServiceTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        Path data = tempDir.resolve("data");
        Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        PhotoVaultKeyStore.resetForTesting();
    }

    @AfterEach
    void tearDown() {
        PhotoVaultKeyStore.resetForTesting();
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
    }

    @Test
    @DisplayName("导出恢复文件→删除密钥→正确口令恢复后可解密原照片")
    void exportAndRestoreKey() throws Exception {
        PhotoVaultKeyStore.loadOrCreate();
        byte[] plain = "synthetic-photo".getBytes(StandardCharsets.UTF_8);
        Path encrypted = PhotoVault.encryptBytes(plain,
                PhotoVault.newPhotoPath("synthetic-photo"));
        Path recovery = tempDir.resolve("photo-key.fakr");
        char[] passphrase = "correct horse battery staple".toCharArray();
        PhotoKeyRecoveryService.exportKey(recovery, passphrase);
        assertTrue(Files.isRegularFile(recovery));
        byte[] recoveryBytes = Files.readAllBytes(recovery);
        assertFalse(new String(recoveryBytes, StandardCharsets.ISO_8859_1)
                .contains("yapv"));

        Files.deleteIfExists(PhotoVaultKeyStore.keyPath());
        PhotoVaultKeyStore.resetForTesting();
        assertThrows(PhotoVault.VaultException.class, () -> PhotoVault.decryptToBytes(encrypted));
        assertTrue(PhotoKeyRecoveryService.importKey(recovery, passphrase, false));
        assertArrayEquals(plain, PhotoVault.decryptToBytes(encrypted));
    }

    @Test
    @DisplayName("错误口令不恢复、不静默覆盖现有不同密钥")
    void wrongPassphraseAndExistingKeyAreSafe() throws Exception {
        PhotoVaultKeyStore.loadOrCreate();
        Path recovery = tempDir.resolve("key.fakr");
        PhotoKeyRecoveryService.exportKey(recovery, "right".toCharArray());
        assertThrows(PhotoKeyRecoveryService.RecoveryException.class,
                () -> PhotoKeyRecoveryService.importKey(recovery, "wrong".toCharArray(), true));
        assertTrue(Files.isRegularFile(PhotoVaultKeyStore.keyPath()));

        // 生成另一把不同密钥，导入旧恢复文件时必须拒绝覆盖
        Path keyPath = PhotoVaultKeyStore.keyPath();
        Files.move(keyPath, tempDir.resolve("old-key.bin"));
        PhotoVaultKeyStore.resetForTesting();
        PhotoVaultKeyStore.loadOrCreate();
        assertThrows(PhotoKeyRecoveryService.RecoveryException.class,
                () -> PhotoKeyRecoveryService.importKey(recovery, "right".toCharArray(), false));
    }
}
