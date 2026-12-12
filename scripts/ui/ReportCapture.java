import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.Parent;
import javafx.stage.Stage;
import javafx.util.Duration;
import javafx.animation.PauseTransition;
import model.*;
import service.*;
import storage.*;
import util.*;
import ui.*;
import java.io.File;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;

public class ReportCapture {
    public static void main(String[] args) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        Platform.startup(latch::countDown);
        Platform.setImplicitExit(false);
        latch.await();
        Platform.runLater(() -> {
            try {
                Database.initialize();
                TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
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
                VolumeCalculator volume = new VolumeCalculator();
                IntensityCalculator intensity = new IntensityCalculator();
                FatigueEstimator fatigue = new FatigueEstimator();
                InjuryRiskAnalyzer risk = new InjuryRiskAnalyzer(volume, intensity, fatigue);
                ProgressAnalyzer progress = new ProgressAnalyzer(intensity, fatigue);
                PlanScoringService scoring = new PlanScoringService(volume, intensity, fatigue, risk);
                TrainingSuggestionEngine suggestion = new TrainingSuggestionEngine(volume, intensity, fatigue, progress);
                AnalysisResultPane pane = new AnalysisResultPane();
                ReportPage page = new ReportPage(plan, pane,
                        new ReportPage.Services(scoring, fatigue, progress, suggestion, risk),
                        new ReportPage.Host() {
                            @Override public Scene scene() { return null; }
                            @Override public void showAlert(javafx.scene.control.Alert.AlertType type,
                                                            String titleKey, String messageKey, Object... args) {
                                System.out.println("ALERT " + titleKey + " " + messageKey);
                            }
                        }, LanguageManager.getInstance());
                Parent root = (Parent) page.createView();
                Scene scene = new Scene(root, 1400, 880);
                Stage stage = new Stage();
                stage.setScene(scene);
                stage.show();
                stage.toFront();
                stage.requestFocus();
                UIStyleManager.getInstance().setMainScene(scene);
                PauseTransition wait = new PauseTransition(Duration.seconds(5));
                wait.setOnFinished(e -> {
                    try {
                        javafx.scene.web.WebView web = (javafx.scene.web.WebView) pane.getView();
                        System.out.println("WEB w=" + web.getWidth() + " prefW=" + web.getPrefWidth()
                                + " zoom=" + web.getZoom() + " h=" + web.getHeight());
                        String html = pane.getCurrentHtmlReport();
                        Files.writeString(new File(".oil-ui/3.2.1/report-debug.html").toPath(), html);
                        javafx.scene.image.WritableImage img = scene.getRoot().snapshot(null, null);
                        javax.imageio.ImageIO.write(javafx.embed.swing.SwingFXUtils.fromFXImage(img, null),
                                "png", new File(".oil-ui/3.2.1/report-debug.png"));
                    } catch (Exception ex) { ex.printStackTrace(); }
                    Platform.exit();
                });
                wait.play();
                page.showDefaultReportIfPossible();
            } catch (Throwable t) { t.printStackTrace(); System.exit(2); }
        });
    }
}
