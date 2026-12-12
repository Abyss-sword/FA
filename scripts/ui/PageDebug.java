import javafx.application.Platform;
import javafx.animation.PauseTransition;
import javafx.scene.Scene;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Label;
import javafx.scene.layout.Region;
import javafx.stage.Stage;
import javafx.util.Duration;
import model.*;
import service.*;
import storage.*;
import ui.*;
import util.*;
import java.io.File;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.CountDownLatch;

/** 3.2.2 P0 真实布局证据：日程默认选中与历史主从比例。 */
public final class PageDebug {
    static MainView view;
    static Scene scene;
    static Stage stage;
    static java.util.List<Runnable> steps = new ArrayList<>();
    static int index;

    public static void main(String[] args) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        Platform.startup(latch::countDown);
        Platform.setImplicitExit(false);
        latch.await();
        Platform.runLater(PageDebug::plan);
    }

    static void plan() {
        try {
            Database.initialize();
            TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
            new DatabaseTrainingPlanStorage().savePlanDefinition(plan);
            seed(plan);
            VolumeCalculator volume = new VolumeCalculator();
            IntensityCalculator intensity = new IntensityCalculator();
            FatigueEstimator fatigue = new FatigueEstimator();
            InjuryRiskAnalyzer risk = new InjuryRiskAnalyzer(volume, intensity, fatigue);
            ProgressAnalyzer progress = new ProgressAnalyzer(intensity, fatigue);
            PlanScoringService scoring = new PlanScoringService(volume, intensity, fatigue, risk);
            TrainingSuggestionEngine suggestion = new TrainingSuggestionEngine(volume, intensity, fatigue, progress);
            view = new MainView(plan, scoring, progress, fatigue, suggestion, risk);
            scene = new Scene(view, 1440, 900);
            stage = new Stage();
            stage.setScene(scene);
            stage.show();
            util.UIStyleManager.getInstance().setMainScene(scene);
            steps.add(() -> { });
            steps.add(() -> view.showPage("training"));
            steps.add(() -> view.showSubPage("schedule"));
            steps.add(() -> { });
            steps.add(PageDebug::captureSchedule);
            steps.add(() -> view.showSubPage("records"));
            steps.add(() -> { });
            steps.add(PageDebug::captureRecords);
            steps.add(() -> view.showPage("coach"));
            steps.add(() -> view.showSubPage("report"));
            for (int i = 0; i < 6; i++) {
                steps.add(() -> { });
            }
            steps.add(() -> captureReport(0.0, "report-top.png"));
            steps.add(() -> captureReport(0.5, "report-mid.png"));
            steps.add(() -> captureReport(0.72, "report-tables.png"));
            steps.add(() -> captureReport(0.82, "report-setstatus.png"));
            steps.add(() -> captureReport(0.86, "report-actions.png"));
            steps.add(() -> captureReport(1.0, "report-end.png"));
            runNext();
        } catch (Throwable t) { t.printStackTrace(); System.exit(2); }
    }

    static void runNext() {
        if (index >= steps.size()) { Platform.exit(); return; }
        PauseTransition wait = new PauseTransition(Duration.millis(index == 0 ? 1400 : 500));
        wait.setOnFinished(e -> { try { steps.get(index++).run(); } catch (Throwable t) { t.printStackTrace(); } runNext(); });
        wait.play();
    }

    static void scheduleState() { }

    static void captureSchedule() {
        scene.getRoot().applyCss();
        scene.getRoot().layout();
        scene.getRoot().applyCss();
        scene.getRoot().layout();
        int rows = 0;
        javafx.scene.Node table = scene.getRoot().lookup(".table-view");
        Label detailTitle = (Label) scene.getRoot().lookup(".detail-title");
        System.out.println("SCHEDULE_ROWS_LOOKUP=" + (table == null ? "null" : "present"));
        System.out.println("SCHEDULE_DETAIL_TITLE=" + (detailTitle == null ? "null" : detailTitle.getText()));
        save(scene, "schedule.png");
    }

    static void captureRecords() {
        scene.getRoot().applyCss();
        scene.getRoot().layout();
        int count = 0;
        for (javafx.scene.Node node : scene.getRoot().lookupAll(".training-split")) {
            if (node instanceof SplitPane split && count == 0) {
                System.out.println("RECORD_DIV=" + Arrays.toString(split.getDividerPositions()));
                for (javafx.scene.Node child : split.getItems()) {
                    System.out.println("RECORD_CHILD_W=" + ((Region) child).getWidth() + " MIN=" + ((Region) child).getMinWidth());
                }
                count++;
            }
        }
        save(scene, "records.png");
    }

    static void captureReport(double position, String name) {
        scene.getRoot().applyCss();
        scene.getRoot().layout();
        javafx.scene.Node node = scene.getRoot().lookup(".report-page-scroll");
        if (node instanceof javafx.scene.control.ScrollPane scroll) {
            scroll.setVvalue(position);
            scene.getRoot().applyCss();
            scene.getRoot().layout();
        }
        int tables = scene.getRoot().lookupAll(".content-table").size();
        System.out.println("REPORT_TABLES=" + tables + " POS=" + position);
        save(scene, name);
    }

    static void save(Scene scene, String name) {
        try {
            javafx.scene.image.WritableImage img = scene.getRoot().snapshot(null, null);
            javax.imageio.ImageIO.write(javafx.embed.swing.SwingFXUtils.fromFXImage(img, null), "png",
                    new File(".oil-ui/3.2.4/" + name));
            System.out.println("SAVED " + name);
        } catch (Exception ex) { ex.printStackTrace(); }
    }

    static void seed(TrainingPlan plan) {
        LocalDate today = LocalDate.now();
        List<Exercise> exercises = plan.getExercises();
        for (int day = 9; day >= 1; day -= 3) {
            TrainingSession session = new TrainingSession(today.minusDays(day));
            for (int i = 0; i < 3 && i < exercises.size(); i++) {
                TrainingSet a = new TrainingSet(60.0 + i * 10, 8); a.setState(TrainingSet.STATE_COMPLETED);
                TrainingSet b = new TrainingSet(62.5 + i * 10, 6); b.setState(TrainingSet.STATE_COMPLETED);
                session.addRecord(new TrainingRecord(exercises.get(i), List.of(a, b), 8.0, 0));
            }
            plan.addSession(session);
            try { new TrainingSessionStorage().saveSession(plan, session); } catch (RuntimeException ignored) { }
        }
        // 3.2.3 异常组证据：完成/跳过/未完成/热身 + 未知 RPE
        TrainingSession abnormal = new TrainingSession(today.minusDays(12));
        TrainingSet mixedCompleted = new TrainingSet(50, 10);
        mixedCompleted.setState(TrainingSet.STATE_COMPLETED);
        TrainingSet mixedSkipped = new TrainingSet(60, 5);
        mixedSkipped.setState(TrainingSet.STATE_SKIPPED);
        TrainingSet mixedPending = new TrainingSet(70, 6);
        mixedPending.setState(TrainingSet.STATE_PLANNED);
        TrainingSet mixedWarmup = new TrainingSet(40, 8);
        mixedWarmup.setWarmup(true);
        mixedWarmup.setState(TrainingSet.STATE_COMPLETED);
        abnormal.addRecord(new TrainingRecord(exercises.get(0),
                List.of(mixedCompleted, mixedSkipped, mixedPending, mixedWarmup), 0.0, 0));
        plan.addSession(abnormal);
        try { new TrainingSessionStorage().saveSession(plan, abnormal); } catch (RuntimeException ignored) { }
        try {
            List<PlannedWorkoutStore.PlannedExercise> planned = new ArrayList<>();
            for (int i = 0; i < 3 && i < exercises.size(); i++) {
                planned.add(new PlannedWorkoutStore.PlannedExercise(exercises.get(i).getName(), 3, 8, 8.0, 60 + i * 10));
            }
            PlannedWorkoutStore.save(plan.getName(), List.of(
                    new PlannedWorkoutStore.PlannedWorkout(today, "", "push", planned),
                    new PlannedWorkoutStore.PlannedWorkout(today.plusDays(2), "", "pull", planned)));
        } catch (RuntimeException ignored) { }
    }
}
