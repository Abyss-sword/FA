package util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/**
 * 3.5-A 版本单一来源守护：pom / version.properties / AppInfo / CloudApiClient 必须一致。
 */
class AppInfoVersionTest {

    private static final String PLACEHOLDER = "$" + "{";

    @Test
    void appInfoMatchesFilteredVersionPropertiesAndPom() throws Exception {
        Properties properties = new Properties();
        try (InputStream input = AppInfo.class.getResourceAsStream("/version.properties")) {
            assertNotNull(input, "version.properties 未打包进 classpath");
            properties.load(input);
        }
        String filtered = properties.getProperty("version", "").trim();
        assertFalse(filtered.isBlank(), "version.properties 的 version 为空");
        assertFalse(filtered.contains(PLACEHOLDER), "version.properties 未被 Maven 过滤");
        assertTrue(filtered.matches("[0-9]+\\.[0-9]+\\.[0-9]+.*"), "版本格式异常：" + filtered);
        assertEquals(filtered, AppInfo.VERSION);
        assertEquals(AppInfo.VERSION, application.cloud.api.CloudApiClient.CLIENT_VERSION);
        assertFalse("3.3.0".equals(AppInfo.VERSION), "AppInfo 不得再硬编码 3.3.0");
    }

    @Test
    void pomVersionMatchesAppInfoVersion() throws Exception {
        Path pom = Path.of("pom.xml");
        assertTrue(Files.isRegularFile(pom), "pom.xml 不存在（测试需在仓库根运行）");
        String text = Files.readString(pom, StandardCharsets.UTF_8);
        Matcher matcher = Pattern.compile("<version>([^<]+)</version>").matcher(text);
        assertTrue(matcher.find(), "pom.xml 缺少 project version");
        assertEquals(matcher.group(1).trim(), AppInfo.VERSION,
                "pom.xml 版本与 AppInfo 不一致（版本单一来源被破坏）");
    }

    @Test
    void appInfoDoesNotExposePlaceholdersOrSecrets() {
        assertFalse(AppInfo.APP_NAME.contains(PLACEHOLDER));
        assertFalse(AppInfo.BUILD_TIME.contains(PLACEHOLDER));
        assertFalse(AppInfo.GIT_COMMIT.contains(PLACEHOLDER));
    }
}

