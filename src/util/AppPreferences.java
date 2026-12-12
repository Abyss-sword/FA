package util;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Properties;

/**
 * 应用级偏好设置（保存在数据目录的 app_prefs.properties）。
 *
 * <p>与主题/语言偏好分开存放，避免把“是否显示欢迎页”等启动选项混进样式文件。
 */
public final class AppPreferences {

    /** 启动时是否显示欢迎页。 */
    public static final String WELCOME_SHOW_ON_STARTUP = "welcome.show";
    /** 首次启动向导是否已完成，避免每次启动重复出现。 */
    public static final String SETUP_COMPLETED = "setup.completed";
    /** 窗口宽度（像素）。 */
    public static final String WINDOW_WIDTH = "window.width";
    /** 窗口高度（像素）。 */
    public static final String WINDOW_HEIGHT = "window.height";
    /** 窗口左上角 X。 */
    public static final String WINDOW_X = "window.x";
    /** 窗口左上角 Y。 */
    public static final String WINDOW_Y = "window.y";
    /** 上次退出时是否最大化。 */
    public static final String WINDOW_MAXIMIZED = "window.maximized";
    /** 上次停留的一级页面索引。 */
    public static final String LAST_VIEW = "ui.lastView";

    /** 3.2.2：上次启动时已展示过的版本（用于区分日常启动与版本更新说明）。 */
    public static final String LAST_SEEN_VERSION = "app.lastSeenVersion";

    /** M1-06：默认使用新的专注训练工作区；设为 false 可回退旧的现场训练对话框。 */
    public static final String FOCUS_WORKOUT_ENABLED = "workout.focus.enabled";

    private static final String FILE_NAME = "app_prefs.properties";

    private AppPreferences() {
    }

    public static boolean getBoolean(String key, boolean defaultValue) {
        return Boolean.parseBoolean(load().getProperty(key, String.valueOf(defaultValue)));
    }

    public static int getInt(String key, int defaultValue) {
        try {
            return Integer.parseInt(load().getProperty(key, String.valueOf(defaultValue)).trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    public static void setInt(String key, int value) {
        Properties properties = load();
        properties.setProperty(key, String.valueOf(value));
        save(properties);
    }

    public static String getString(String key, String defaultValue) {
        return load().getProperty(key, defaultValue == null ? "" : defaultValue);
    }

    public static void setString(String key, String value) {
        Properties properties = load();
        properties.setProperty(key, value == null ? "" : value);
        save(properties);
    }

    public static double getDouble(String key, double defaultValue) {
        try {
            return Double.parseDouble(load().getProperty(key, String.valueOf(defaultValue)).trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    public static void setDouble(String key, double value) {
        Properties properties = load();
        properties.setProperty(key, String.valueOf(value));
        save(properties);
    }

    public static void setBoolean(String key, boolean value) {
        Properties properties = load();
        properties.setProperty(key, String.valueOf(value));
        save(properties);
    }

    public static void remove(String key) {
        Properties properties = load();
        properties.remove(key);
        save(properties);
    }

    private static File resolveFile() {
        try {
            return StoragePaths.dataDir().resolve(FILE_NAME).toFile();
        } catch (Exception e) {
            return new File(FILE_NAME);
        }
    }

    private static Properties load() {
        Properties properties = new Properties();
        File file = resolveFile();
        if (file.exists()) {
            try (FileInputStream in = new FileInputStream(file)) {
                properties.load(in);
            } catch (IOException e) {
                AppLog.error("读取应用偏好失败: " + e.getMessage(), e);
            }
        }
        return properties;
    }

    private static void save(Properties properties) {
        File file = resolveFile();
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            try (FileOutputStream out = new FileOutputStream(file)) {
                properties.store(out, "FitnessAnalyzer application preferences");
            }
        } catch (IOException e) {
            AppLog.error("保存应用偏好失败: " + e.getMessage(), e);
        }
    }
}
