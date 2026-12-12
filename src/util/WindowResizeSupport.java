package util;

import javafx.scene.Cursor;
import javafx.scene.Scene;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.stage.Stage;

/**
 * 无边框窗口的拖拽缩放支持：在场景四边/四角 6px 范围内按下并拖动即可调整窗口大小。
 * 仅用于主窗口（StageStyle.UNDECORATED）。
 */
public final class WindowResizeSupport {

    private static final double BORDER = 6.0;
    private static final int NONE = 0, N = 1, S = 2, E = 4, W = 8;

    private WindowResizeSupport() {
    }

    public static void install(Stage stage) {
        if (stage == null) {
            return;
        }
        if (stage.getScene() != null) {
            install(stage.getScene(), stage);
        } else {
            stage.sceneProperty().addListener((obs, oldScene, newScene) -> {
                if (newScene != null) {
                    install(newScene, stage);
                }
            });
        }
    }

    private static void install(Scene scene, Stage stage) {
        final int[] mode = {NONE};
        final double[] start = new double[6];

        scene.addEventFilter(MouseEvent.MOUSE_MOVED, event -> {
            if (stage.isMaximized() || stage.isFullScreen()) {
                scene.setCursor(Cursor.DEFAULT);
                return;
            }
            scene.setCursor(cursorFor(zone(scene, event)));
        });

        scene.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
            if (event.getButton() != MouseButton.PRIMARY || stage.isMaximized() || stage.isFullScreen()) {
                return;
            }
            int zone = zone(scene, event);
            if (zone == NONE) {
                return;
            }
            mode[0] = zone;
            start[0] = stage.getX();
            start[1] = stage.getY();
            start[2] = stage.getWidth();
            start[3] = stage.getHeight();
            start[4] = event.getScreenX();
            start[5] = event.getScreenY();
            event.consume();
        });

        scene.addEventFilter(MouseEvent.MOUSE_DRAGGED, event -> {
            if (mode[0] == NONE) {
                return;
            }
            double dx = event.getScreenX() - start[4];
            double dy = event.getScreenY() - start[5];
            double minW = Math.max(stage.getMinWidth(), 640);
            double minH = Math.max(stage.getMinHeight(), 480);
            double x = start[0], y = start[1], w = start[2], h = start[3];
            if ((mode[0] & E) != 0) {
                w = Math.max(minW, start[2] + dx);
            }
            if ((mode[0] & S) != 0) {
                h = Math.max(minH, start[3] + dy);
            }
            if ((mode[0] & W) != 0) {
                w = Math.max(minW, start[2] - dx);
                x = start[0] + (start[2] - w);
            }
            if ((mode[0] & N) != 0) {
                h = Math.max(minH, start[3] - dy);
                y = start[1] + (start[3] - h);
            }
            stage.setX(x);
            stage.setY(y);
            stage.setWidth(w);
            stage.setHeight(h);
            event.consume();
        });

        scene.addEventFilter(MouseEvent.MOUSE_RELEASED, event -> {
            mode[0] = NONE;
            scene.setCursor(Cursor.DEFAULT);
        });
    }

    private static int zone(Scene scene, MouseEvent event) {
        double x = event.getSceneX();
        double y = event.getSceneY();
        double w = scene.getWidth();
        double h = scene.getHeight();
        if (x < 0 || y < 0 || x > w || y > h) {
            return NONE;
        }
        int zone = NONE;
        if (y <= BORDER) {
            zone |= N;
        } else if (y >= h - BORDER) {
            zone |= S;
        }
        if (x <= BORDER) {
            zone |= W;
        } else if (x >= w - BORDER) {
            zone |= E;
        }
        return zone;
    }

    private static Cursor cursorFor(int zone) {
        return switch (zone) {
            case N -> Cursor.N_RESIZE;
            case S -> Cursor.S_RESIZE;
            case E -> Cursor.E_RESIZE;
            case W -> Cursor.W_RESIZE;
            case N | W -> Cursor.NW_RESIZE;
            case N | E -> Cursor.NE_RESIZE;
            case S | W -> Cursor.SW_RESIZE;
            case S | E -> Cursor.SE_RESIZE;
            default -> Cursor.DEFAULT;
        };
    }
}
