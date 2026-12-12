package app;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Windows 无边框窗口补丁：给 JavaFX UNDECORATED 窗口补上原生最小化位，
 * 让点击任务栏图标时能按 Windows 习惯最小化。
 */
public final class WinWindowStyle {

    private static boolean loaded;
    private static boolean initialized;

    private WinWindowStyle() {
    }

    public static void enableTaskbarMinimize() {
        if (!System.getProperty("os.name", "").toLowerCase().contains("win")) {
            return;
        }
        if (!initialized) {
            initialized = true;
            try (InputStream stream = WinWindowStyle.class.getResourceAsStream(
                    "/resources/icons/win_style.dll")) {
                if (stream != null) {
                    Path dll = Files.createTempFile("fitnessanalyzer-win-style", ".dll");
                    Files.copy(stream, dll, StandardCopyOption.REPLACE_EXISTING);
                    dll.toFile().deleteOnExit();
                    System.load(dll.toAbsolutePath().toString());
                    loaded = true;
                }
            } catch (Throwable ignored) {
                loaded = false;
            }
        }
        if (loaded) {
            try {
                enableMinimize0();
            } catch (Throwable ignored) {
                // 原生补丁失败时不影响主界面
            }
        }
    }

    private static native boolean enableMinimize0();
}
