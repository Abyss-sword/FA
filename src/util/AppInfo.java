package util;

import java.io.InputStream;
import java.util.Properties;

/**
 * 应用元信息（版本等）唯一来源。
 *
 * <p>Maven 构建时把 src/resources/version.properties 资源过滤为实际版本/构建时间/
 * git commit；运行时从 classpath 读取。IDE 直接运行时若读到未过滤的占位符，则回退到
 * FALLBACK_VERSION，不会把占位符展示给用户。</p>
 */
public final class AppInfo {

    /** 资源缺失/未过滤时的回退版本；发布构建必须与 pom version 一致（有测试守护）。 */
    public static final String FALLBACK_VERSION = "3.5.0";

    public static final String VERSION;
    public static final String BUILD_TIME;
    public static final String GIT_COMMIT;
    public static final String APP_NAME;

    static {
        Properties properties = new Properties();
        try (InputStream input = AppInfo.class.getResourceAsStream("/version.properties")) {
            if (input != null) {
                properties.load(input);
            }
        } catch (Exception ignored) {
            // 资源不可读时使用回退值；不记录任何敏感信息
        }
        VERSION = clean(properties.getProperty("version"), FALLBACK_VERSION);
        APP_NAME = clean(properties.getProperty("appName"), "FitnessAnalyzer");
        BUILD_TIME = clean(properties.getProperty("buildTime"), "");
        GIT_COMMIT = clean(properties.getProperty("gitCommit"), "");
    }

    private static String clean(String value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String text = value.trim();
        if (text.isEmpty() || text.contains("$" + "{")) {
            return fallback;
        }
        return text;
    }

    private AppInfo() {
    }
}

