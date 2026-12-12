import javafx.application.Platform;
import javafx.animation.PauseTransition;
import javafx.scene.Scene;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import javafx.util.Duration;
import util.*;
import ui.*;
import java.io.File;
import java.util.concurrent.CountDownLatch;

/** 3.2.2 欢迎页三种启动状态证据：首次 / 日常 / 版本更新。 */
public final class WelcomeCapture {
    static Stage stage;
    static File out;

    public static void main(String[] args) throws Exception {
        out = new File(args[0]); out.mkdirs();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.startup(latch::countDown);
        Platform.setImplicitExit(false);
        latch.await();
        Platform.runLater(() -> {
            StackPane root = new StackPane();
            Scene scene = new Scene(root, 1200, 800);
            stage = new Stage();
            stage.setScene(scene);
            stage.show();
            UIStyleManager.getInstance().setMainScene(scene);
            if (args.length > 1 && "update".equals(args[1])) {
                showMode("update", "zh-day-welcome-update.png", true, "3.2.1", () -> Platform.exit());
            } else {
                showMode("first", "zh-day-welcome-first.png", false, "", () ->
                        showMode("daily", "zh-day-welcome-daily.png", true, AppInfo.VERSION, () ->
                                showMode("update", "zh-day-welcome-update.png", true, "3.2.1", () -> Platform.exit())));
            }
        });
    }

    static void showMode(String name, String file, boolean setup, String lastSeen, Runnable next) {
        AppPreferences.setBoolean(AppPreferences.SETUP_COMPLETED, setup);
        AppPreferences.setString(AppPreferences.LAST_SEEN_VERSION, lastSeen);
        AppPreferences.setBoolean(AppPreferences.WELCOME_SHOW_ON_STARTUP, true);
        Runnable[] advance = {next};
        PauseTransition first = new PauseTransition(Duration.millis(700));
        first.setOnFinished(e -> {
            for (javafx.stage.Window window : javafx.stage.Window.getWindows()) {
                if (window == stage || !window.isShowing()) continue;
                if (window instanceof Stage extra) {
                    extra.setAlwaysOnTop(true);
                    extra.toFront();
                }
                PauseTransition shoot = new PauseTransition(Duration.millis(350));
                shoot.setOnFinished(e2 -> {
                    try {
                        java.awt.Robot robot = new java.awt.Robot();
                        java.awt.Rectangle bounds = new java.awt.Rectangle(
                                (int) Math.round(window.getX()), (int) Math.round(window.getY()),
                                (int) Math.round(window.getWidth()), (int) Math.round(window.getHeight()));
                        java.awt.image.BufferedImage shot = robot.createScreenCapture(bounds);
                        javax.imageio.ImageIO.write(shot, "png", new File(out, file));
                        System.out.println("CAPTURED " + file + " mode=" + name + " " + shot.getWidth() + "x" + shot.getHeight());
                    } catch (Exception ex) { ex.printStackTrace(); }
                    window.hide();
                    advance[0].run();
                });
                shoot.play();
                return;
            }
            advance[0].run();
        });
        first.play();
        Platform.runLater(() -> WelcomeDialog.show(stage));
    }
}
