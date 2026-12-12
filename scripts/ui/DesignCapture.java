import javafx.application.Platform;
import javafx.animation.PauseTransition;
import javafx.scene.*;
import javafx.scene.layout.*;
import javafx.stage.Stage;
import javafx.util.Duration;
import model.*;
import service.*;
import storage.*;
import ui.*;
import ui.training.ExerciseLibraryView;
import ui.agent.AgentChatPanel;
import ui.content.GuideContentView;
import util.*;
import java.io.File;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.CountDownLatch;

/** 3.2.1 内容与阅读页面证据：欢迎页、操作指南、动作教学、报告正文、AI 长文本。 */
public final class DesignCapture {
    static Stage stage;
    static Scene mainScene;
    static StackPane host;
    static java.util.List<String> stylesheets;
    static File outDir;
    static TrainingPlan plan;
    static ReportPage reportPage;
    static int total, failures;

    public static void main(String[] args) throws Exception {
        outDir = new File(args[0]);
        outDir.mkdirs();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.startup(latch::countDown);
        Platform.setImplicitExit(false);
        latch.await();
        Platform.runLater(DesignCapture::setup);
    }

    static void setup() {
        try {
            Database.initialize();
            plan = new MemoryTrainingPlanStorage().getDemoPlan();
            for (int day = 9; day >= 1; day -= 3) {
                TrainingSession session = new TrainingSession(LocalDate.now().minusDays(day));
                for (int i = 0; i < 3 && i < plan.getExercises().size(); i++) {
                    TrainingSet s1 = new TrainingSet(60.0 + i * 10, 8);
                    s1.setState(TrainingSet.STATE_COMPLETED);
                    TrainingSet s2 = new TrainingSet(62.5 + i * 10, 6);
                    s2.setState(TrainingSet.STATE_COMPLETED);
                    session.addRecord(new TrainingRecord(plan.getExercises().get(i), List.of(s1, s2), 8.0, 0));
                }
                plan.addSession(session);
            }
            host = new StackPane();
            host.getStyleClass().add("theme-day");
            mainScene = new Scene(host, 1440, 900);
            stage = new Stage();
            stage.setScene(mainScene);
            stage.show();
            UIStyleManager.getInstance().setMainScene(mainScene);
            stylesheets = mainScene.getStylesheets();
            runGuide();
        } catch (Throwable t) { t.printStackTrace(); System.exit(2); }
    }

    static void next(Runnable runnable, long delayMs) {
        PauseTransition wait = new PauseTransition(Duration.millis(delayMs));
        wait.setOnFinished(e -> { try { runnable.run(); } catch (Throwable t) { failures++; t.printStackTrace(); Platform.exit(); } });
        wait.play();
    }

    static void capture(Node node, int width, int height, String file) {
        try {
            StackPane wrap = new StackPane(node);
            wrap.getStyleClass().addAll("theme-day");
            Scene scene = new Scene(wrap, width, height);
            scene.getStylesheets().addAll(stylesheets);
            stage.setScene(scene);
            stage.setWidth(width + 13);
            stage.setHeight(height + 37);
            stage.setAlwaysOnTop(true);
            stage.toFront();
            scene.getRoot().applyCss();
            scene.getRoot().layout();
            javafx.scene.image.WritableImage image = scene.getRoot().snapshot(null, null);
            javax.imageio.ImageIO.write(javafx.embed.swing.SwingFXUtils.fromFXImage(image, null), "png",
                    new File(outDir, file));
            System.out.println("CAPTURED " + file);
            total++;
        } catch (Throwable t) { failures++; t.printStackTrace(); }
    }

    static void runGuide() {
        Node guide = new GuideContentView().create();
        capture(guide, 1160, 820, "zh-day-guide.png");
        next(DesignCapture::runTeaching, 300);
    }

    static void runTeaching() {
        ExerciseLibraryView library = new ExerciseLibraryView(plan, () -> { }, () -> mainScene);
        library.selectExercise("深蹲");
        capture(library.getView(), 1280, 820, "zh-day-exercise-teaching.png");
        next(DesignCapture::runReport, 300);
    }

    static void runReport() {
        VolumeCalculator volume = new VolumeCalculator();
        IntensityCalculator intensity = new IntensityCalculator();
        FatigueEstimator fatigue = new FatigueEstimator();
        InjuryRiskAnalyzer risk = new InjuryRiskAnalyzer(volume, intensity, fatigue);
        ProgressAnalyzer progress = new ProgressAnalyzer(intensity, fatigue);
        PlanScoringService scoring = new PlanScoringService(volume, intensity, fatigue, risk);
        TrainingSuggestionEngine suggestion = new TrainingSuggestionEngine(volume, intensity, fatigue, progress);
        reportPage = new ReportPage(plan, new AnalysisResultPane(),
                new ReportPage.Services(scoring, fatigue, progress, suggestion, risk),
                new ReportPage.Host() {
                    @Override public Scene scene() { return mainScene; }
                    @Override public void showAlert(javafx.scene.control.Alert.AlertType type,
                                                    String titleKey, String messageKey, Object... args) { }
                }, LanguageManager.getInstance());
        Node view = reportPage.createView();
        StackPane wrap = new StackPane(view);
        wrap.getStyleClass().add("theme-day");
        Scene scene = new Scene(wrap, 1440, 900);
        scene.getStylesheets().addAll(stylesheets);
        stage.setScene(scene);
        stage.setWidth(1453);
        stage.setHeight(937);
        stage.setAlwaysOnTop(true);
        stage.toFront();
        scene.getRoot().applyCss();
        scene.getRoot().layout();
        reportPage.showDefaultReportIfPossible();
        waitForReport(scene, 0);
    }

    static void waitForReport(Scene scene, int attempt) {
        next(() -> {
            scene.getRoot().applyCss();
            scene.getRoot().layout();
            boolean ready = !scene.getRoot().lookupAll(".content-reader").isEmpty();
            if (ready || attempt >= 20) {
                captureScene(scene, "zh-day-report-body.png");
                next(DesignCapture::runWelcome, 400);
            } else {
                waitForReport(scene, attempt + 1);
            }
        }, 300);
    }

    static void captureScene(Scene scene, String file) {
        try {
            scene.getRoot().applyCss();
            scene.getRoot().layout();
            javafx.scene.image.WritableImage image = scene.getRoot().snapshot(null, null);
            javax.imageio.ImageIO.write(javafx.embed.swing.SwingFXUtils.fromFXImage(image, null), "png",
                    new File(outDir, file));
            System.out.println("CAPTURED " + file);
            total++;
        } catch (Throwable t) { failures++; t.printStackTrace(); }
    }

    static void runWelcome() {
        AppPreferences.setBoolean(AppPreferences.WELCOME_SHOW_ON_STARTUP, true);
        PauseTransition first = new PauseTransition(Duration.millis(700));
        first.setOnFinished(e -> {
            for (javafx.stage.Window window : javafx.stage.Window.getWindows()) {
                if (window == stage || !window.isShowing()) continue;
                if (window instanceof Stage extraStage) {
                    extraStage.setAlwaysOnTop(true);
                    extraStage.toFront();
                }
                PauseTransition shoot = new PauseTransition(Duration.millis(350));
                shoot.setOnFinished(e2 -> {
                    try {
                        java.awt.Robot robot = new java.awt.Robot();
                        java.awt.Rectangle bounds = new java.awt.Rectangle(
                                (int) Math.round(window.getX()), (int) Math.round(window.getY()),
                                (int) Math.round(window.getWidth()), (int) Math.round(window.getHeight()));
                        java.awt.image.BufferedImage shot = robot.createScreenCapture(bounds);
                        javax.imageio.ImageIO.write(shot, "png", new File(outDir, "zh-day-welcome.png"));
                        System.out.println("CAPTURED zh-day-welcome.png " + shot.getWidth() + "x" + shot.getHeight());
                        total++;
                    } catch (Exception ex) { failures++; ex.printStackTrace(); }
                    window.hide();
                    runAi();
                });
                shoot.play();
                return;
            }
            runAi();
        });
        first.play();
        Platform.runLater(() -> WelcomeDialog.show(stage));
    }

    static void runAi() {
        stage.setScene(mainScene);
        stage.setWidth(1453);
        stage.setHeight(937);
        AgentChatPanel panel = new AgentChatPanel(plan, () -> mainScene, () -> { });
        StackPane wrap = new StackPane(panel.createView());
        wrap.getStyleClass().add("theme-day");
        Scene scene = new Scene(wrap, 1080, 820);
        scene.getStylesheets().addAll(stylesheets);
        stage.setScene(scene);
        stage.setWidth(1093);
        stage.setHeight(857);
        stage.setAlwaysOnTop(true);
        stage.toFront();
        scene.getRoot().applyCss();
        scene.getRoot().layout();
        javafx.scene.control.TextArea input = (javafx.scene.control.TextArea) scene.getRoot().lookup("#agent-input");
        javafx.scene.control.Button send = (javafx.scene.control.Button) scene.getRoot().lookup("#agent-send");
        javafx.scene.control.CheckBox preview = (javafx.scene.control.CheckBox) scene.getRoot().lookup("#agent-preview");
        if (preview != null) {
            preview.setSelected(false);
        }
        if (input != null && send != null) {
            input.setText("请根据我最近的训练，给出本周剩余训练安排，并说明依据和风险。");
            send.fire();
        }
        waitForAi(scene, 0);
    }

    static void waitForAi(Scene scene, int attempt) {
        next(() -> {
            javafx.scene.control.Label status = (javafx.scene.control.Label) scene.getRoot().lookup("#agent-status");
            String text = status == null ? "" : status.getText();
            boolean running = text != null && text.contains(LanguageManager.getInstance().getString("agent.status.running"));
            boolean hasAnswer = !scene.getRoot().lookupAll(".chat-bubble-ai").isEmpty();
            if ((!running && hasAnswer) || attempt >= 30) {
                next(() -> {
                    scene.getRoot().applyCss();
                    scene.getRoot().layout();
                    javafx.scene.Node scroll = scene.getRoot().lookup(".ai-messages-scroll");
                    if (scroll instanceof javafx.scene.control.ScrollPane sp) {
                        sp.setVvalue(1.0);
                    }
                    scene.getRoot().applyCss();
                    scene.getRoot().layout();
                    captureScene(scene, "zh-day-ai-longtext.png");
                    System.out.println("TOTAL=" + total + " FAILED=" + failures);
                    Platform.exit();
                }, 900);
            } else {
                waitForAi(scene, attempt + 1);
            }
        }, 400);
    }
}
