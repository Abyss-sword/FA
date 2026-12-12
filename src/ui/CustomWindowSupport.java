package ui;

import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import javafx.stage.StageStyle;

/**
 * 自定义无边框窗口（用于图表等二级窗口，统一去掉原生白色标题栏）。
 *
 * <p>自绘标题栏：左侧标题、右侧关闭按钮、可拖动；根容器使用 CSS 圆角/阴影，
 * 场景背景透明，避免出现白色矩形边角。
 */
public final class CustomWindowSupport {

    private CustomWindowSupport() {
    }

    /**
     * 创建并显示一个自定义标题栏窗口。
     *
     * @param title 窗口标题
     * @param content 窗口内容（会占满标题栏以下区域）
     * @param width 初始宽度
     * @param height 初始高度
     * @param ownerScene 宿主场景（用于样式表/owner）
     */
    public static Stage show(String title, Parent content, double width, double height, Scene ownerScene) {
        Stage stage = new Stage();
        stage.initStyle(StageStyle.TRANSPARENT);
        if (ownerScene != null && ownerScene.getWindow() != null) {
        }

        Label titleLabel = new Label(title);
        titleLabel.getStyleClass().add("custom-window-title");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Button closeButton = new Button("✕");
        closeButton.getStyleClass().add("custom-window-close");
        closeButton.setFocusTraversable(false);
        closeButton.setOnAction(event -> stage.close());

        HBox titleBar = new HBox(10, titleLabel, spacer, closeButton);
        titleBar.getStyleClass().add("custom-window-titlebar");
        titleBar.setAlignment(Pos.CENTER_LEFT);
        installDrag(titleBar, stage);

        VBox root = new VBox(titleBar, content);
        root.getStyleClass().add("custom-window-root");
        util.AppFont.apply(root);
        VBox.setVgrow(content, Priority.ALWAYS);

        Scene scene = new Scene(root, width, height);
        scene.setFill(Color.TRANSPARENT);
        StyleSupport.applyWindowStyles(scene, ownerScene);
        stage.setScene(scene);
        stage.setMinWidth(500);
        stage.setMinHeight(400);
        stage.show();
        javafx.application.Platform.runLater(app.WinWindowStyle::enableTaskbarMinimize);
        return stage;
    }

    private static void installDrag(HBox titleBar, Stage stage) {
        final double[] offset = new double[2];
        titleBar.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
            offset[0] = event.getScreenX() - stage.getX();
            offset[1] = event.getScreenY() - stage.getY();
        });
        titleBar.addEventFilter(MouseEvent.MOUSE_DRAGGED, event -> {
            stage.setX(event.getScreenX() - offset[0]);
            stage.setY(event.getScreenY() - offset[1]);
        });
    }
}
