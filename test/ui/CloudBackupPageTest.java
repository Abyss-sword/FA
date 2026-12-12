package ui.identity;

import application.backup.BackupException;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceRegistry;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.identity.IdentityDatabase;
import util.LanguageManager;
import util.StoragePaths;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Cloud backup page checks: i18n coverage without a display and node wiring with JavaFX.
 * No test touches a real cloud service.
 */
class CloudBackupPageTest {

    private static boolean fxReady;
    private static Path dataDir;

    @TempDir
    Path root;

    @BeforeAll
    static void setUp() throws Exception {
        dataDir = Files.createTempDirectory("fa-cloud-backup-ui-");
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        LanguageManager.resetForTesting();
        LanguageManager.getInstance().setCurrentLanguage(LanguageManager.Language.CHINESE);
        fxReady = IdentityUiFxSupport.startToolkit();
    }

    @AfterAll
    static void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        LanguageManager.resetForTesting();
    }

    @Test
    @DisplayName("i18n: every page key exists in both locales and cloud keys are symmetric")
    void pageKeysExistInBothLocales() throws Exception {
        Map<String, String> zh = load(Path.of("src", "messages_zh_CN.properties"));
        Map<String, String> en = load(Path.of("src", "messages_en_US.properties"));
        Set<String> keys = sourceKeys();
        assertTrue(keys.size() > 140, "page should use a substantial number of i18n keys");
        for (String key : keys) {
            assertTrue(zh.containsKey(key), "Chinese messages miss key: " + key);
            assertTrue(en.containsKey(key), "English messages miss key: " + key);
        }
        assertTrue(zh.containsKey("account.nav.cloudBackup"));
        assertTrue(en.containsKey("account.nav.cloudBackup"));
        Set<String> zhCloud = keysWithPrefix(zh, "account.cloudBackup.");
        Set<String> enCloud = keysWithPrefix(en, "account.cloudBackup.");
        assertEquals(zhCloud, enCloud, "cloud backup keys must be symmetric");
        assertTrue(zhCloud.size() >= 200, "cloud backup key count is too small: " + zhCloud.size());
    }

    @Test
    @DisplayName("i18n: every BackupException code has localized copy")
    void everyBackupErrorCodeHasCopy() throws Exception {
        Map<String, String> zh = load(Path.of("src", "messages_zh_CN.properties"));
        Map<String, String> en = load(Path.of("src", "messages_en_US.properties"));
        for (BackupException.Code code : BackupException.Code.values()) {
            String key = "account.cloudBackup.error." + code.name();
            assertTrue(zh.containsKey(key), "Chinese messages miss error code: " + code.name());
            assertTrue(en.containsKey(key), "English messages miss error code: " + code.name());
        }
    }

    @Test
    @DisplayName("source: page does not hardcode Chinese user copy")
    void pageHasNoHardcodedChinese() throws Exception {
        String source = Files.readString(Path.of("src", "ui", "identity", "CloudBackupPage.java"),
                StandardCharsets.UTF_8);
        for (int index = 0; index < source.length(); index++) {
            int code = source.charAt(index);
            assertFalse(code >= 0x4E00 && code <= 0x9FFF,
                    "hardcoded CJK text found at index " + index);
        }
    }

    @Test
    @DisplayName("page builds in local-only mode and exposes stable control ids")
    void pageBuildsWithoutCloudService() throws Exception {
        assumeTrue(fxReady, "JavaFX display is unavailable; skipping UI smoke test");
        WorkspaceRegistry registry = registry();
        LocalWorkspace workspace = WorkspaceBootstrap.createDefaultWorkspace(registry, null,
                "Cloud backup test");
        IdentityUiFxSupport.onFx(() -> {
            CloudBackupPage page = CloudBackupPage.create(null, registry, workspace, null);
            LanguageManager lang = LanguageManager.getInstance();
            assertEquals(CloudBackupPage.ID_PAGE, page.getId());
            Label status = (Label) IdentityUiFxSupport.findById(page, CloudBackupPage.ID_STATUS);
            assertNotNull(status);
            assertEquals(lang.getString("account.cloudBackup.status.notConfigured"),
                    status.getText());
            assertNotNull(IdentityUiFxSupport.findById(page, CloudBackupPage.ID_REFRESH));
            assertNotNull(IdentityUiFxSupport.findById(page, CloudBackupPage.ID_ENABLE));
            assertNotNull(IdentityUiFxSupport.findById(page, CloudBackupPage.ID_DISABLE));
            assertNotNull(IdentityUiFxSupport.findById(page, CloudBackupPage.ID_BACKUP_NOW));
            assertNotNull(IdentityUiFxSupport.findById(page, CloudBackupPage.ID_CANCEL));
            assertNotNull(IdentityUiFxSupport.findById(page, CloudBackupPage.ID_SCOPE_PHOTOS));
            assertNotNull(IdentityUiFxSupport.findById(page, CloudBackupPage.ID_SCOPE_AI));
            assertNotNull(IdentityUiFxSupport.findById(page, CloudBackupPage.ID_SCOPE_MEMORY));
            assertNotNull(IdentityUiFxSupport.findById(page, CloudBackupPage.ID_INIT_RECOVERY));
            assertNotNull(IdentityUiFxSupport.findById(page, CloudBackupPage.ID_ROTATE_RECOVERY));
            assertNotNull(IdentityUiFxSupport.findById(page, CloudBackupPage.ID_HISTORY_LIST));
            assertNotNull(IdentityUiFxSupport.findById(page, CloudBackupPage.ID_RESTORE_PREVIEW));
            assertNotNull(IdentityUiFxSupport.findById(page, CloudBackupPage.ID_RESTORE_NEW));
            assertNotNull(IdentityUiFxSupport.findById(page, CloudBackupPage.ID_DELETE));
            assertNotNull(IdentityUiFxSupport.findById(page, CloudBackupPage.ID_QUOTA));
            assertNotNull(IdentityUiFxSupport.findById(page, CloudBackupPage.ID_ERROR));
            Label local = (Label) IdentityUiFxSupport.findById(page,
                    CloudBackupPage.ID_LOCAL_SUMMARY);
            assertNotNull(local);
            assertEquals(lang.getString("account.cloudBackup.local.empty"), local.getText());
            Button init = (Button) IdentityUiFxSupport.findById(page,
                    CloudBackupPage.ID_INIT_RECOVERY);
            assertFalse(init.isManaged(), "recovery initialization stays hidden without cloud");
            ListView<?> history = (ListView<?>) IdentityUiFxSupport.findById(page,
                    CloudBackupPage.ID_HISTORY_LIST);
            assertTrue(history.getItems().isEmpty());
            page.dispose();
            return null;
        });
    }

    @Test
    @DisplayName("page builds without registry or workspace and still renders a status")
    void pageBuildsWithoutWorkspace() throws Exception {
        assumeTrue(fxReady, "JavaFX display is unavailable; skipping UI smoke test");
        IdentityUiFxSupport.onFx(() -> {
            CloudBackupPage page = CloudBackupPage.create(null, null, null, null);
            Node status = IdentityUiFxSupport.findById(page, CloudBackupPage.ID_STATUS);
            assertNotNull(status);
            page.dispose();
            return null;
        });
    }

    private WorkspaceRegistry registry() {
        IdentityDatabase database = new IdentityDatabase(root.resolve("identity.db"));
        database.initialize();
        return new WorkspaceRegistry(database, root);
    }

    private static Map<String, String> load(Path path) throws IOException {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        Map<String, String> values = new LinkedHashMap<>();
        for (String name : properties.stringPropertyNames()) {
            values.put(name, properties.getProperty(name));
        }
        return values;
    }

    private static Set<String> keysWithPrefix(Map<String, String> values, String prefix) {
        Set<String> keys = new TreeSet<>();
        for (String key : values.keySet()) {
            if (key.startsWith(prefix)) {
                keys.add(key);
            }
        }
        return keys;
    }

    private static Set<String> sourceKeys() throws IOException {
        String source = Files.readString(Path.of("src", "ui", "identity", "CloudBackupPage.java"),
                StandardCharsets.UTF_8);
        String quote = Character.toString(34);
        String marker = quote + "account.cloudBackup.";
        Set<String> keys = new TreeSet<>();
        int index = source.indexOf(marker);
        while (index >= 0) {
            int start = index + quote.length();
            int end = source.indexOf(quote, start);
            if (end < 0) {
                break;
            }
            String key = source.substring(start, end);
            if (!key.endsWith(".")) {
                keys.add(key);
            }
            index = source.indexOf(marker, end + quote.length());
        }
        return keys;
    }
}