package util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** M4.5 硬化：语言偏好持久化与重启加载。 */
class LanguagePersistenceTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        Path data = tempDir.resolve("data");
        Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        LanguageManager.resetForTesting();
        AppPreferences.remove(LanguageManager.LANGUAGE_PREF_KEY);
    }

    @AfterEach
    void tearDown() {
        LanguageManager.resetForTesting();
        AppPreferences.remove(LanguageManager.LANGUAGE_PREF_KEY);
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
    }

    @Test
    @DisplayName("切换语言写入偏好；重建单例后按英文/中文加载")
    void persistsAndReloadsLanguage() {
        LanguageManager manager = LanguageManager.getInstance();
        manager.setCurrentLanguage(LanguageManager.Language.ENGLISH);
        assertEquals("en_US", AppPreferences.getString(LanguageManager.LANGUAGE_PREF_KEY, ""));
        LanguageManager.resetForTesting();
        assertEquals(LanguageManager.Language.ENGLISH,
                LanguageManager.getInstance().getCurrentLanguage());
        LanguageManager.getInstance().setCurrentLanguage(LanguageManager.Language.CHINESE);
        LanguageManager.resetForTesting();
        assertEquals(LanguageManager.Language.CHINESE,
                LanguageManager.getInstance().getCurrentLanguage());
    }
}
