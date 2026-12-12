import application.identity.LocalWorkspace;
import application.identity.WorkspaceRegistry;
import javafx.application.Platform;
import javafx.embed.swing.SwingFXUtils;
import javafx.scene.Scene;
import javafx.scene.control.ScrollPane;
import javafx.scene.image.WritableImage;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import storage.identity.IdentityDatabase;
import ui.identity.CloudBackupPage;
import util.LanguageManager;
import util.UIStyleManager;

import javax.imageio.ImageIO;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 3.5-A 云备份页视觉审查取材：真实 JavaFX 工具包 + 真实页面（未配置云服务状态），
 * 四主题 x 中英 x 800x600 顶部/底部截图，数据全部在隔离临时目录，不访问云/真实数据。
 */
public final class CloudBackupCapture {

    private static final int VIEW_W = 800;
    private static final int VIEW_H = 600;
    private static final List<String> problems = new ArrayList<>();
    private static Path out;
    private static WorkspaceRegistry registry;
    private static LocalWorkspace workspace;
    private static Stage stage;
    private static ScrollPane scroll;
    private static int captured;

    public static void main(String[] args) throws Exception {
        out = Path.of(args.length > 0 ? args[0] : "docs/evidence/3.5-a/ui");
        Files.createDirectories(out);
        Path root = Path.of("target", "cloud-backup-capture", "data");
        Files.createDirectories(root);
        IdentityDatabase identity = new IdentityDatabase(root.resolve("identity.db"));
        identity.initialize();
        registry = new WorkspaceRegistry(identity, root);
        workspace = registry.createWorkspace("云备份视觉审查", null);
        registry.markWorkspaceVerified(workspace.id(), 20);

        CountDownLatch ready = new CountDownLatch(1);
        Platform.startup(ready::countDown);
        ready.await();

        UIStyleManager.UIStyle[] themes = {
                UIStyleManager.UIStyle.DAY_MODE,
                UIStyleManager.UIStyle.NIGHT_MODE,
                UIStyleManager.UIStyle.COOL_TONE,
                UIStyleManager.UIStyle.WARM_TONE
        };
        for (String[] language : new String[][] {{"zh", "ZH_CN"}, {"en", "EN_US"}}) {
            for (UIStyleManager.UIStyle theme : themes) {
                runFx(() -> render(language[0], theme));
                captured++;
            }
        }
        runFx(CloudBackupCapture::closeStage);
        Platform.exit();
        System.out.println("TOTAL=" + captured);
        System.out.println("PROBLEMS=" + problems.size());
        for (String problem : problems) {
            System.out.println("PROBLEM=" + problem);
        }
        System.out.println("OUT=" + out.toAbsolutePath());
        if (!problems.isEmpty()) {
            System.exit(2);
        }
    }

    private static void render(String languageCode, UIStyleManager.UIStyle theme) {
        closeStage();
        LanguageManager.Language language = "en".equals(languageCode)
                ? LanguageManager.Language.ENGLISH : LanguageManager.Language.CHINESE;
        LanguageManager.getInstance().setCurrentLanguage(language);
        UIStyleManager.getInstance().setCurrentStyle(theme);
        UIStyleManager.getInstance().setMainScene(null);

        CloudBackupPage page = CloudBackupPage.create(null, registry, workspace, null);
        page.setPrefWidth(VIEW_W - 40);
        scroll = new ScrollPane(page);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        Scene scene = new Scene(scroll, VIEW_W, VIEW_H);
        UIStyleManager.getInstance().setMainScene(scene);
        stage = new Stage(StageStyle.DECORATED);
        stage.setScene(scene);
        stage.setTitle("FitnessAnalyzer - Cloud Backup Visual Review");
        stage.show();
        scroll.applyCss();
        scroll.layout();
        snapshot(languageCode, theme, "top", 0.0);
        snapshot(languageCode, theme, "bottom", 1.0);
        snapshotFull(languageCode, theme);
    }

    private static void snapshot(String language, UIStyleManager.UIStyle theme, String part,
                                 double vvalue) {
        scroll.setVvalue(vvalue);
        scroll.applyCss();
        scroll.layout();
        WritableImage image = scroll.snapshot(null, null);
        write(image, language + "-" + theme.getCssFileName() + "-" + part + ".png");
    }

    private static void snapshotFull(String language, UIStyleManager.UIStyle theme) {
        WritableImage image = scroll.getContent().snapshot(null, null);
        write(image, language + "-" + theme.getCssFileName() + "-full.png");
    }

    private static void write(WritableImage image, String name) {
        try {
            Path file = out.resolve("cloud-backup-" + name);
            ImageIO.write(SwingFXUtils.fromFXImage(image, null), "png", file.toFile());
            if (image.getWidth() < 100 || image.getHeight() < 100) {
                problems.add("image too small: " + name);
            }
        } catch (Exception e) {
            problems.add("write failed: " + name + " (" + e.getClass().getSimpleName() + ")");
        }
    }

    private static void runFx(Runnable action) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Platform.runLater(() -> {
            try {
                action.run();
            } catch (Throwable t) {
                failure.set(t);
            } finally {
                latch.countDown();
            }
        });
        latch.await();
        if (failure.get() != null) {
            throw new IllegalStateException("JavaFX capture failed", failure.get());
        }
        Thread.sleep(150);
    }

    private static void closeStage() {
        if (stage != null) {
            stage.close();
            stage = null;
        }
    }
}
