import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.web.WebView;
import javafx.stage.Stage;
import javafx.animation.PauseTransition;
import javafx.util.Duration;
import java.io.File;
import java.util.concurrent.CountDownLatch;

public class WebViewCharsetTest {
    public static void main(String[] args) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        Platform.startup(latch::countDown);
        Platform.setImplicitExit(false);
        latch.await();
        Platform.runLater(() -> {
            try {
                String html = "<html><head><meta charset='UTF-8'></head><body style='font-family:\'Microsoft YaHei UI\';font-size:28px'>训练分析报告 卧推 深蹲</body></html>";
                WebView view = new WebView();
                Scene scene = new Scene(view, 800, 200);
                Stage stage = new Stage();
                stage.setScene(scene);
                stage.show();
                view.getEngine().loadContent(html, "text/html; charset=UTF-8");
                PauseTransition wait = new PauseTransition(Duration.seconds(4));
                wait.setOnFinished(e -> {
                    try {
                        javafx.scene.image.WritableImage img = view.snapshot(null, null);
                        javax.imageio.ImageIO.write(javafx.embed.swing.SwingFXUtils.fromFXImage(img, null), "png",
                                new File(".oil-ui/3.2.1/webview-charset.png"));
                    } catch (Exception ex) { ex.printStackTrace(); }
                    Platform.exit();
                });
                wait.play();
            } catch (Throwable t) { t.printStackTrace(); System.exit(2); }
        });
    }
}
