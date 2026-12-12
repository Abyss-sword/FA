package sync;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 最小 UI 的中英文案必须成对存在（契约 §7）；缺键会让界面显示内部键名。 */
class SyncMessagesTest {

    private static final List<String> REQUIRED_KEYS = List.of(
            "sync.menu.entry",
            "sync.menu.entry.disabled",
            "sync.dialog.title",
            "sync.dialog.intro",
            "sync.dialog.status.loading",
            "sync.dialog.status.enabled",
            "sync.dialog.status.disabled",
            "sync.dialog.status.notConfigured",
            "sync.dialog.status.keyReady",
            "sync.dialog.status.keyMissing",
            "sync.dialog.status.keyVersion",
            "sync.dialog.status.lastSync",
            "sync.dialog.status.cursor",
            "sync.dialog.status.conflicts",
            "sync.dialog.status.unavailable",
            "sync.dialog.status.credentialHint",
            "sync.dialog.enable",
            "sync.dialog.disable",
            "sync.dialog.syncNow",
            "sync.dialog.publishNow",
            "sync.dialog.refresh",
            "sync.dialog.autoNote",
            "sync.dialog.conflicts.title",
            "sync.dialog.conflicts.empty",
            "sync.dialog.conflicts.entry",
            "sync.dialog.enabled",
            "sync.dialog.disabled",
            "sync.dialog.synced",
            "sync.dialog.published",
            "sync.dialog.needCredential",
            "sync.dialog.credentialInvalid",
            "sync.error.SYNC_NOT_ENABLED",
            "sync.error.NOT_CONFIGURED",
            "sync.error.NOT_SIGNED_IN",
            "sync.error.NOT_BOUND",
            "sync.error.KEY_UNAVAILABLE",
            "sync.error.REENABLE_REQUIRED",
            "sync.error.NETWORK_ERROR",
            "sync.error.SERVER_ERROR",
            "sync.error.CRYPTO_FAILURE",
            "sync.toast.imported");

    @Test
    void chineseAndEnglishBundlesContainEverySyncKey() throws Exception {
        Map<String, String> zh = load("/messages_zh_CN.properties");
        Map<String, String> en = load("/messages_en_US.properties");
        for (String key : REQUIRED_KEYS) {
            assertTrue(zh.containsKey(key), "中文缺键：" + key);
            assertTrue(en.containsKey(key), "英文缺键：" + key);
            assertFalse(zh.get(key).isBlank(), "中文空值：" + key);
            assertFalse(en.get(key).isBlank(), "英文空值：" + key);
        }
        assertNotEquals(zh.get("sync.dialog.title"), en.get("sync.dialog.title"));
        assertTrue(zh.get("sync.dialog.title").contains("同步"));
        assertTrue(en.get("sync.dialog.title").contains("Sync"));
    }

    private static Map<String, String> load(String resource) throws Exception {
        Map<String, String> values = new LinkedHashMap<>();
        try (InputStream input = SyncMessagesTest.class.getResourceAsStream(resource)) {
            assertTrue(input != null, "找不到资源：" + resource);
            String text = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            for (String line : text.split("\\R")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) {
                    continue;
                }
                int split = trimmed.indexOf('=');
                if (split > 0) {
                    values.put(trimmed.substring(0, split).trim(),
                            trimmed.substring(split + 1).trim());
                }
            }
        }
        return values;
    }
}
