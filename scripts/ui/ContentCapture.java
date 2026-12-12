import javafx.application.Platform;
import javafx.animation.PauseTransition;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Stage;
import javafx.util.Duration;
import model.TrainingPlan;
import storage.MemoryTrainingPlanStorage;
import ui.*;
import ui.agent.AgentChatPanel;
import ui.content.GuideContentView;
import ui.training.ExerciseLibraryView;
import util.*;
import java.io.File;
import java.util.concurrent.CountDownLatch;

/** 3.2.2 内容主题/语言/缩放与 AI 长文本证据。 */
public final class ContentCapture {
    static Stage stage;
    static Scene baseScene;
    static File out;
    static java.util.List<String> sheets;

    public static void main(String[] args) throws Exception {
        out = new File(args[0]); out.mkdirs();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.startup(latch::countDown);
        Platform.setImplicitExit(false);
        latch.await();
        Platform.runLater(() -> {
            StackPane host = new StackPane();
            host.getStyleClass().add("theme-day");
            baseScene = new Scene(host, 1440, 800);
            stage = new Stage(); stage.setScene(baseScene); stage.show();
            UIStyleManager.getInstance().setMainScene(baseScene);
            sheets = baseScene.getStylesheets();
            String[][] themes = {{"day","DAY_MODE"},{"night","NIGHT_MODE"},{"cool","COOL_TONE"},{"warm","WARM_TONE"}};
            for (String[] theme : themes) {
                captureGuide("zh", theme, 100, "guide-zh-" + theme[0] + ".png");
            }
            LANG().setCurrentLanguage(LanguageManager.Language.ENGLISH);
            captureGuide("en", new String[]{"day","DAY_MODE"}, 100, "guide-en-day.png");
            LANG().setCurrentLanguage(LanguageManager.Language.CHINESE);
            captureGuide("zh", new String[]{"day","DAY_MODE"}, 150, "guide-zh-day-150.png");
            captureTeaching();
            captureAi();
        });
    }

    static LanguageManager LANG() { return LanguageManager.getInstance(); }

    static void captureGuide(String lang, String[] theme, int scale, String file) {
        StackPane wrap = new StackPane();
        wrap.getStyleClass().add("theme-" + theme[0]);
        GuideContentView guide = new GuideContentView();
        wrap.getChildren().add(guide.create());
        Scene scene = new Scene(wrap, 1160, 820);
        scene.getStylesheets().addAll(sheets);
        stage.setScene(scene);
        UIStyleManager.getInstance().setCurrentStyle(UIStyleManager.UIStyle.valueOf(theme[1]));
        if (scale != 100) UiScale.applyWithScale(scene, scale);
        scene.getRoot().applyCss(); scene.getRoot().layout();
        save(scene, file);
        stage.setScene(baseScene);
    }

    static void captureTeaching() {
        TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
        ExerciseLibraryView library = new ExerciseLibraryView(plan, () -> { }, () -> baseScene);
        library.selectExercise("深蹲");
        StackPane wrap = new StackPane(library.getView()); wrap.getStyleClass().add("theme-day");
        Scene scene = new Scene(wrap, 1280, 820);
        scene.getStylesheets().addAll(sheets);
        stage.setScene(scene);
        scene.getRoot().applyCss(); scene.getRoot().layout();
        save(scene, "teaching-zh-day.png");
    }

    static void captureAi() {
        TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
        AgentChatPanel panel = new AgentChatPanel(plan, () -> baseScene, () -> { });
        StackPane wrap = new StackPane(panel.createView()); wrap.getStyleClass().add("theme-day");
        Scene scene = new Scene(wrap, 1080, 820);
        scene.getStylesheets().addAll(sheets);
        stage.setScene(scene);
        scene.getRoot().applyCss(); scene.getRoot().layout();
        TextArea input = (TextArea) scene.getRoot().lookup("#agent-input");
        Button send = (Button) scene.getRoot().lookup("#agent-send");
        CheckBox preview = (CheckBox) scene.getRoot().lookup("#agent-preview");
        if (preview != null) preview.setSelected(false);
        if (input != null && send != null) {
            input.setText("请根据我最近的训练，给出本周剩余训练安排，并说明依据和风险。");
            send.fire();
        }
        waitAi(scene, 0);
    }

    static void waitAi(Scene scene, int attempt) {
        PauseTransition wait = new PauseTransition(Duration.millis(400));
        wait.setOnFinished(e -> {
            boolean answer = !scene.getRoot().lookupAll(".chat-bubble-ai").isEmpty();
            if ((answer && attempt > 2) || attempt >= 25) {
                scene.getRoot().applyCss(); scene.getRoot().layout();
                save(scene, "ai-longtext-zh-day.png");
                System.out.println("TOTAL_DONE");
                Platform.exit();
            } else waitAi(scene, attempt + 1);
        });
        wait.play();
    }

    static void save(Scene scene, String file) {
        try {
            javafx.scene.image.WritableImage img = scene.getRoot().snapshot(null, null);
            javax.imageio.ImageIO.write(javafx.embed.swing.SwingFXUtils.fromFXImage(img, null), "png", new File(out, file));
            System.out.println("CAPTURED " + file);
        } catch (Exception ex) { ex.printStackTrace(); }
    }
}
