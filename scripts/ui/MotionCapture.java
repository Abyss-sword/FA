import javafx.animation.KeyFrame;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.*;
import javafx.stage.Stage;
import javafx.util.Duration;
import ui.motion.Motion;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import javax.imageio.*;
import javax.imageio.metadata.*;
import javax.imageio.stream.*;
import org.w3c.dom.NodeList;

/** 3.2.1 动效录制：按场景逐帧截图，输出 GIF 与 storyboard PNG。 */
public final class MotionCapture {
    static Stage stage;
    static StackPane host;
    static Scene scene;
    static File outDir;
    static List<BufferedImage> frames = new ArrayList<>();
    static Timeline recorder;
    static Runnable onDone;
    static int index;

    public static void main(String[] args) throws Exception {
        outDir = new File(args[0]);
        outDir.mkdirs();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.startup(latch::countDown);
        Platform.setImplicitExit(false);
        latch.await();
        Platform.runLater(() -> {
            try {
                host = new StackPane();
                host.getStyleClass().add("theme-day");
                host.setStyle("-fx-background-color: #F5F3EE;");
                scene = new Scene(host, 1100, 700);
                stage = new Stage();
                stage.setScene(scene);
                stage.show();
                util.UIStyleManager.getInstance().setMainScene(scene);
                next();
            } catch (Throwable t) { t.printStackTrace(); System.exit(2); }
        });
    }

    static void next() {
        switch (index++) {
            case 0 -> record("page", () -> {
                VBox first = page("今日", "今天练推 · 9 组");
                host.getChildren().setAll(first);
                PauseTransition wait = new PauseTransition(Duration.millis(120));
                wait.setOnFinished(e -> {
                    VBox second = page("训练", "本周已安排 2 天");
                    host.getChildren().setAll(second);
                    Motion.pageIn(second);
                });
                wait.play();
            }, 220);
            case 1 -> record("detail", () -> {
                ui.shell.DetailPane pane = new ui.shell.DetailPane();
                HBox box = new HBox(12, new StackPane(new Label("列表")), pane);
                pane.setPrefWidth(420);
                host.getChildren().setAll(box);
                PauseTransition wait = new PauseTransition(Duration.millis(120));
                wait.setOnFinished(e -> pane.show("我的训练计划", "13 个动作 · 3 次训练",
                        new VBox(6, new Label("深蹲 3×8 @60 kg"), new Label("卧推 3×8 @70 kg"))));
                wait.play();
            }, 320);
            case 2 -> record("sidebar", () -> {
                ui.shell.NavigationController nav = new ui.shell.NavigationController();
                BorderPane root = new BorderPane(nav.view());
                root.setCenter(new StackPane(new Label("页面内容")));
                host.getChildren().setAll(root);
                PauseTransition wait = new PauseTransition(Duration.millis(120));
                wait.setOnFinished(e -> nav.setCollapsed(true));
                wait.play();
            }, 340);
            case 3 -> record("collapse", () -> {
                VBox box = new VBox(10, new Label("快速记录"), new Label("食物名称 / 份量 / 热量"));
                box.getStyleClass().add("v2-card");
                VBox hidden = new VBox(6, new Label("蛋白 g"), new Label("碳水 g"), new Label("脂肪 g"));
                hidden.setVisible(false);
                hidden.setManaged(false);
                VBox root = new VBox(12, new Label("饮食"), box, hidden);
                host.getChildren().setAll(root);
                PauseTransition wait = new PauseTransition(Duration.millis(120));
                wait.setOnFinished(e -> Motion.collapse(hidden, true));
                wait.play();
            }, 300);
            case 4 -> record("set-complete", () -> {
                VBox row = new VBox(4, new Label("1   60 kg × 8   已完成"));
                row.getStyleClass().addAll("focus-set-row", "focus-set-row-current");
                row.setPadding(new javafx.geometry.Insets(12));
                host.getChildren().setAll(new VBox(10, new Label("当前组"), row));
                PauseTransition wait = new PauseTransition(Duration.millis(120));
                wait.setOnFinished(e -> Motion.pulse(row));
                wait.play();
            }, 320);
            case 5 -> record("progress", () -> {
                ProgressBar bar = new ProgressBar(0.1);
                bar.getStyleClass().add("v2-bar");
                bar.setPrefWidth(420);
                host.getChildren().setAll(new VBox(8, new Label("目标进度"), bar));
                PauseTransition wait = new PauseTransition(Duration.millis(120));
                wait.setOnFinished(e -> Motion.progress(bar, 0.85));
                wait.play();
            }, 400);
            case 6 -> record("ai-tool-step", () -> {
                VBox card = new VBox(4, new Label("工具结果 · 训练量"), new Label("数据依据 3 条证据"));
                card.getStyleClass().add("agent-evidence");
                VBox list = new VBox(8);
                host.getChildren().setAll(list);
                PauseTransition wait = new PauseTransition(Duration.millis(120));
                wait.setOnFinished(e -> { list.getChildren().add(card); Motion.toolStep(card); });
                wait.play();
            }, 300);
            case 7 -> record("toast", () -> {
                VBox toast = new VBox(new Label("已记录 燕麦牛奶 380 kcal"));
                toast.getStyleClass().add("app-toast");
                toast.setPadding(new javafx.geometry.Insets(12));
                host.getChildren().setAll(new StackPane(toast));
                PauseTransition wait = new PauseTransition(Duration.millis(120));
                wait.setOnFinished(e -> Motion.toast(toast, true));
                wait.play();
            }, 260);
            default -> {
                Motion.setReducedMotion(true);
                System.out.println("REDUCED motion pageIn immediate=" + verifyReduced());
                Motion.setReducedMotion(false);
                System.out.println("TOTAL_GIFS=" + index);
                Platform.exit();
            }
        }
    }

    static boolean verifyReduced() {
        VBox node = new VBox(new Label("reduced"));
        Motion.pageIn(node);
        return node.getOpacity() == 1 && node.getTranslateY() == 0;
    }

    static VBox page(String title, String sub) {
        Label t = new Label(title);
        t.setStyle("-fx-font-size: 28px; -fx-font-weight: bold;");
        VBox box = new VBox(12, t, new Label(sub));
        box.setPadding(new javafx.geometry.Insets(48));
        box.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        box.setStyle("-fx-background-color: #F5F3EE;");
        return box;
    }

    static void record(String name, Runnable setup, int durationMs) {
        frames.clear();
        host.getChildren().clear();
        PauseTransition settle = new PauseTransition(Duration.millis(200));
        settle.setOnFinished(e -> {
            setup.run();
            host.applyCss();
            host.layout();
            recorder = new Timeline(new KeyFrame(Duration.millis(25), ev -> shot()));
            recorder.setCycleCount((int) (durationMs / 25) + 2);
            recorder.setOnFinished(ev -> writeGif(name));
            recorder.play();
        });
        settle.play();
    }

    static void shot() {
        try {
            scene.getRoot().applyCss();
            scene.getRoot().layout();
            javafx.scene.image.WritableImage img = scene.getRoot().snapshot(null, null);
            frames.add(javafx.embed.swing.SwingFXUtils.fromFXImage(img, null));
        } catch (Throwable t) { t.printStackTrace(); }
    }

    static void writeGif(String name) {
        try {
            File gif = new File(outDir, name + ".gif");
            ImageWriter writer = ImageIO.getImageWritersByFormatName("gif").next();
            ImageOutputStream ios = ImageIO.createImageOutputStream(gif);
            writer.setOutput(ios);
            writer.prepareWriteSequence(null);
            for (BufferedImage frame : frames) {
                ImageWriteParam param = writer.getDefaultWriteParam();
                IIOMetadata metadata = writer.getDefaultImageMetadata(
                        ImageTypeSpecifier.createFromBufferedImageType(BufferedImage.TYPE_INT_RGB), param);
                configureMetadata(metadata, 40);
                writer.writeToSequence(new IIOImage(frame, null, metadata), param);
            }
            writer.endWriteSequence();
            ios.close();
            writer.dispose();
            // storyboard: 每 3 帧取一张横向拼接
            List<BufferedImage> picks = new ArrayList<>();
            if (!frames.isEmpty()) {
                picks.add(frames.get(0));
                picks.add(frames.get(frames.size() / 2));
                picks.add(frames.get(frames.size() - 1));
            }
            int w = picks.isEmpty() ? 1 : (int) (picks.get(0).getWidth() * 0.55);
            int h = picks.isEmpty() ? 1 : (int) (picks.get(0).getHeight() * 0.55);
            BufferedImage sheet = new BufferedImage(w * picks.size(), h, BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D g = sheet.createGraphics();
            g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                    java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            for (int i = 0; i < picks.size(); i++) {
                g.drawImage(picks.get(i), i * w, 0, w, h, null);
            }
            g.dispose();
            ImageIO.write(sheet, "png", new File(outDir, name + "-storyboard.png"));
            System.out.println("GIF " + name + " frames=" + frames.size() + " bytes=" + gif.length());
        } catch (Exception ex) { ex.printStackTrace(); }
        next();
    }

    static void configureMetadata(IIOMetadata metadata, int delayMs) throws Exception {
        String format = metadata.getNativeMetadataFormatName();
        IIOMetadataNode root = (IIOMetadataNode) metadata.getAsTree(format);
        IIOMetadataNode gce = new IIOMetadataNode("GraphicControlExtension");
        gce.setAttribute("disposalMethod", "none");
        gce.setAttribute("userInputFlag", "FALSE");
        gce.setAttribute("transparentColorFlag", "FALSE");
        gce.setAttribute("delayTime", String.valueOf(Math.max(2, delayMs / 10)));
        gce.setAttribute("transparentColorIndex", "0");
        root.appendChild(gce);
        IIOMetadataNode apps = new IIOMetadataNode("ApplicationExtensions");
        IIOMetadataNode app = new IIOMetadataNode("ApplicationExtension");
        app.setAttribute("applicationID", "NETSCAPE");
        app.setAttribute("authenticationCode", "2.0");
        app.setUserObject(new byte[]{0x1, 0x0, 0x0});
        apps.appendChild(app);
        root.appendChild(apps);
        metadata.setFromTree(format, root);
    }
}
