package ui;

import javafx.scene.Cursor;
import javafx.scene.Scene;
import javafx.scene.input.MouseEvent;
import javafx.stage.Stage;

/**
 * 无边框窗口的鼠标拉伸支持。
 * <p>JavaFX 的 UNDECORATED 窗口没有系统边框，默认无法用鼠标拖动边缘缩放；
 * 这里在场景根节点安装边缘/四角的命中与拖拽处理。</p>
 */
public final class WindowResizeSupport {

    private static final int EDGE = 7;
    private static final double MIN_WIDTH = 800;
    private static final double MIN_HEIGHT = 600;

    private WindowResizeSupport() {
    }

    public static void install(Stage stage, Scene scene) {
        if (stage == null || scene == null) {
            return;
        }
        stage.setResizable(true);

        final int[] direction = {0};
        final double[] press = new double[6];

        scene.addEventFilter(MouseEvent.MOUSE_MOVED, event -> {
            if (stage.isMaximized() || stage.isFullScreen()) {
                return;
            }
            int dir = direction(scene, event.getSceneX(), event.getSceneY());
            scene.setCursor(cursorFor(dir));
        });

        scene.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
            if (stage.isMaximized() || stage.isFullScreen()) {
                direction[0] = 0;
                return;
            }
            int dir = direction(scene, event.getSceneX(), event.getSceneY());
            direction[0] = dir;
            if (dir != 0) {
                press[0] = event.getScreenX();
                press[1] = event.getScreenY();
                press[2] = stage.getX();
                press[3] = stage.getY();
                press[4] = stage.getWidth();
                press[5] = stage.getHeight();
                event.consume();
            }
        });

        scene.addEventFilter(MouseEvent.MOUSE_DRAGGED, event -> {
            if (direction[0] == 0) {
                return;
            }
            double dx = event.getScreenX() - press[0];
            double dy = event.getScreenY() - press[1];
            double x = press[2];
            double y = press[3];
            double width = press[4];
            double height = press[5];

            if ((direction[0] & 4) != 0) {
                width = Math.max(MIN_WIDTH, press[4] - dx);
                x = press[2] + press[4] - width;
            } else if ((direction[0] & 8) != 0) {
                width = Math.max(MIN_WIDTH, press[4] + dx);
            }
            if ((direction[0] & 1) != 0) {
                height = Math.max(MIN_HEIGHT, press[5] - dy);
                y = press[3] + press[5] - height;
            } else if ((direction[0] & 2) != 0) {
                height = Math.max(MIN_HEIGHT, press[5] + dy);
            }

            stage.setX(x);
            stage.setY(y);
            stage.setWidth(width);
            stage.setHeight(height);
            event.consume();
        });

        scene.addEventFilter(MouseEvent.MOUSE_RELEASED, event -> direction[0] = 0);
    }

    private static int direction(Scene scene, double x, double y) {
        int dir = 0;
        if (x <= EDGE) {
            dir |= 4;
        } else if (x >= scene.getWidth() - EDGE) {
            dir |= 8;
        }
        if (y <= EDGE) {
            dir |= 1;
        } else if (y >= scene.getHeight() - EDGE) {
            dir |= 2;
        }
        return dir;
    }

    private static Cursor cursorFor(int dir) {
        return switch (dir) {
            case 1, 2 -> Cursor.V_RESIZE;
            case 4, 8 -> Cursor.H_RESIZE;
            case 1 | 4 -> Cursor.NW_RESIZE;
            case 1 | 8 -> Cursor.NE_RESIZE;
            case 2 | 4 -> Cursor.SW_RESIZE;
            case 2 | 8 -> Cursor.SE_RESIZE;
            default -> Cursor.DEFAULT;
        };
    }
}
