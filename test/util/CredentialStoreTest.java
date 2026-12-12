package util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import service.AiAnalysisService;
import org.junit.jupiter.api.io.TempDir;

/** API Key 加密存储测试。 */
class CredentialStoreTest {

    @TempDir
    static Path tempDir;

    @BeforeEach
    void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
        StoragePaths.resetForTesting();
        CredentialStore.clear();
    }

    @AfterEach
    void tearDown() {
        CredentialStore.clear();
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
    }

    @Test
    @DisplayName("旧偏好文件中的明文 Key 迁移到加密存储")
    void migratesLegacyPlainKey() {
        AppPreferences.setString(AiAnalysisService.KEY_API_KEY, "legacy-key");
        CredentialStore.clear();
        assertEquals("legacy-key", AiAnalysisService.loadApiKey());
        assertEquals("legacy-key", CredentialStore.load());
        assertTrue(AppPreferences.getString(AiAnalysisService.KEY_API_KEY, "").isBlank(),
                "迁移后偏好文件不应保留明文 Key");
    }

    @Test
    @DisplayName("API Key 加密保存、读取、清除，不落明文")
    void encryptsAndReadsSecret() throws Exception {
        CredentialStore.save("sk-test-123456");
        assertEquals("sk-test-123456", CredentialStore.load());
        String raw = Files.readString(StoragePaths.dataDir().resolve("ai_credential.dat"));
        assertFalse(raw.contains("sk-test-123456"), "文件中不应出现明文 Key");
        assertTrue(raw.contains(":"));

        CredentialStore.clear();
        assertEquals("", CredentialStore.load());
    }
}
