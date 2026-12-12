package ui.shell;

import javafx.application.Platform;
import javafx.geometry.Orientation;
import javafx.scene.control.SplitPane;
import javafx.scene.input.MouseEvent;
import util.AppPreferences;

/**
 * 3.2.2：SplitPane 初始比例、紧凑方向与用户拖动位置持久化。
 *
 * <p>只在真实布局宽度 > 0 后应用比例，避免初始化时百分比被子节点最小宽度改写；
 * 用户拖动结束才写入偏好，程序设置不会污染用户选择。</p>
 */
public final class SplitLayoutPersistence {

    private SplitLayoutPersistence() {
    }

    public static void install(SplitPane split, String key, double wideDefault, double narrowDefault) {
        if (split == null) {
            return;
        }
        split.addEventFilter(MouseEvent.MOUSE_RELEASED, event -> save(split, key));
        split.widthProperty().addListener((obs, oldWidth, newWidth) -> {
            if (newWidth != null && newWidth.doubleValue() > 0) {
                apply(split, key, wideDefault, narrowDefault);
            }
        });
        Platform.runLater(() -> apply(split, key, wideDefault, narrowDefault));
    }

    public static void apply(SplitPane split, String key, double wideDefault, double narrowDefault) {
        if (split == null || split.getItems().size() < 2 || split.getWidth() <= 0) {
            return;
        }
        boolean narrow = split.getOrientation() == Orientation.VERTICAL;
        double fallback = narrow ? narrowDefault : wideDefault;
        double saved = AppPreferences.getDouble(keyFor(split, key, narrow), fallback);
        double ratio = saved >= 0.2 && saved <= 0.85 ? saved : fallback;
        // 等 SplitPane 完成一次子节点布局后再设置，避免最小宽度把 divider 拉回
        Platform.runLater(() -> split.setDividerPositions(ratio));
    }

    public static void save(SplitPane split, String key) {
        if (split == null || split.getItems().size() < 2) {
            return;
        }
        double[] positions = split.getDividerPositions();
        if (positions.length == 0) {
            return;
        }
        double ratio = positions[0];
        if (ratio >= 0.2 && ratio <= 0.85) {
            AppPreferences.setDouble(keyFor(split, key,
                    split.getOrientation() == Orientation.VERTICAL), ratio);
        }
    }

    private static String keyFor(SplitPane split, String key, boolean narrow) {
        return narrow ? key + ".narrow" : key + ".wide";
    }
}
