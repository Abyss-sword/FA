package util;

import javafx.scene.Scene;
import javafx.scene.Parent;

/**
 * 界面缩放（无障碍 / 高 DPI）：在基础字号上按比例放大，改善可读性。
 */
public final class UiScale {

    public static final String KEY = "ui.font.scale";
    private static final double BASE_FONT_PX = 13.0;

    private UiScale() {
    }

    public static int currentScale() {
        int scale = AppPreferences.getInt(KEY, 100);
        return scale >= 100 && scale <= 150 ? scale : 100;
    }

    public static double fontSizePx(int scalePercent) {
        int clamped = Math.max(100, Math.min(150, scalePercent));
        return BASE_FONT_PX * clamped / 100.0;
    }

    /** 应用到当前场景根节点。 */
    public static void apply(Scene scene) {
        if (scene == null) {
            return;
        }
        Parent root = scene.getRoot();
        if (root != null) {
            root.setStyle("-fx-font-size: " + String.format("%.1fpx", fontSizePx(currentScale())) + ";");
        }
    }

    public static void applyWithScale(Scene scene, int scalePercent) {
        if (scene == null) {
            return;
        }
        Parent root = scene.getRoot();
        if (root != null) {
            root.setStyle("-fx-font-size: " + String.format("%.1fpx", fontSizePx(scalePercent)) + ";");
        }
    }
}
