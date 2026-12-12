package ui;

import application.TrainingApplicationService;
import application.planning.PlanSnapshotCodec;
import application.workout.WorkoutLaunchContext;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.TableView;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingSession;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import service.FatigueEstimator;
import service.InjuryRiskAnalyzer;
import service.IntensityCalculator;
import service.PlanScoringService;
import service.PlannedWorkoutStore;
import service.ProgressAnalyzer;
import service.TrainingSuggestionEngine;
import service.VolumeCalculator;
import storage.Database;
import storage.DatabaseTrainingPlanStorage;
import storage.TrainingSessionStorage;
import util.LanguageManager;
import util.StoragePaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Beta 入口验收：通过真实 MainView / 日程表行 / 专注训练对话框与草稿对话框操作，
 * 不直接构造 WorkoutSessionModel 传入预置参数。
 */
class BetaWorkoutGuiAcceptanceTest {

    private static final LanguageManager LANG = LanguageManager.getInstance();
    private static Path dataDir;
    private static boolean fxReady;

    @BeforeAll
    static void setUp() throws Exception {
        dataDir = Files.createTempDirectory("fa-beta-gui-");
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        CountDownLatch latch = new CountDownLatch(1);
        try {
            Platform.startup(latch::countDown);
            Platform.setImplicitExit(false);
        } catch (IllegalStateException alreadyStarted) {
            latch.countDown();
        } catch (Throwable noDisplay) {
            fxReady = false;
            return;
        }
        fxReady = latch.await(20, TimeUnit.SECONDS);
    }

    @AfterAll
    static void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    private enum Mode { SAVE, SAVE_DRAFT, CAPTURE_AND_SAVE }

    private static final class Capture {
        final AtomicReference<String> title = new AtomicReference<>("");
        final AtomicReference<String> progress = new AtomicReference<>("");
    }

    @Test
    @DisplayName("GUI：选非今日日程开始训练，来源/计划日期/处方来自选中对象")
    void nonTodayScheduleUsesSelectedObjectPrescription() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示");
        LocalDate today = LocalDate.now();
        LocalDate planned = today.plusDays(2);
        String planName = "GUI 非今日计划" + System.nanoTime();
        TrainingPlan plan = seedPlan(planName);
        seedSchedule(planName, today, "今天的其他日程", "卧推", 55, 5, 1);
        String targetUuid = seedSchedule(planName, planned, "选中的非今日日程", "卧推", 80, 3, 2);

        try (SessionStage stage = openStage(plan)) {
            startSchedule(stage, targetUuid, Mode.SAVE, null);
            TrainingPlan reloaded = loadPlan(planName);
            List<TrainingSession> sessions = reloaded.getSessions();
            assertEquals(1, sessions.size(), "应只保存一次训练");
            TrainingSession session = sessions.get(0);
            assertEquals(today, session.getDate(), "实际训练日期必须是今天");
            assertEquals(planned, session.getSourcePlannedDate(), "计划日期必须来自选中日程");
            assertEquals(targetUuid, session.getSourceWorkoutUuid());
            assertTrue(session.getSourcePrescriptionRevision() > 0);
            assertEquals(1, session.getRecords().size());
            assertEquals(80.0, session.getRecords().get(0).getSets().get(0).getWeight(), 1e-9,
                    "必须使用选中日程的处方重量，不能混入今天其他日程");
            assertEquals(3, session.getRecords().get(0).getSets().get(0).getReps());
        }
    }

    @Test
    @DisplayName("GUI：同日两条日程分别开始、自由训练不并入已绑定会话")
    void sameDaySchedulesAndFreeWorkoutStayIndependent() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示");
        LocalDate today = LocalDate.now();
        LocalDate planned = today.plusDays(1);
        String planName = "GUI 同日计划" + System.nanoTime();
        TrainingPlan plan = seedPlan(planName);
        String uuidA = seedSchedule(planName, planned, "同日 A", "卧推", 70, 8, 2);
        String uuidB = seedSchedule(planName, planned, "同日 B", "深蹲", 60, 6, 1);

        try (SessionStage stage = openStage(plan)) {
            startSchedule(stage, uuidA, Mode.SAVE, null);
            startSchedule(stage, uuidB, Mode.SAVE, null);
            callOnFx(() -> { stage.view.showPage("records"); return null; });
            Thread.sleep(300);
            startFree(stage, Mode.SAVE);

            TrainingPlan reloaded = loadPlan(planName);
            List<TrainingSession> onDate = reloaded.getSessionsByDate(today);
            assertEquals(3, onDate.size(), "两个日程 + 一次自由训练必须各保留独立会话");
            TrainingSession sessionA = findBySource(onDate, uuidA);
            TrainingSession sessionB = findBySource(onDate, uuidB);
            TrainingSession free = onDate.stream().filter(s -> s.getSourceWorkoutUuid() == null)
                    .findFirst().orElseThrow();
            assertNotNull(sessionA);
            assertNotNull(sessionB);
            assertEquals(70.0, sessionA.getRecords().get(0).getSets().get(0).getWeight(), 1e-9);
            assertEquals(60.0, sessionB.getRecords().get(0).getSets().get(0).getWeight(), 1e-9);
            assertNull(free.getSourceWorkoutUuid());
            assertEquals(0, free.getSourcePrescriptionRevision());
            assertNull(free.getSourcePlannedDate());
        }
    }

    @Test
    @DisplayName("GUI：草稿按来源隔离，切换日程不恢复其他来源草稿")
    void draftRestoreIsSourceIsolated() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示");
        LocalDate today = LocalDate.now();
        LocalDate planned = today.plusDays(1);
        String planName = "GUI 草稿计划" + System.nanoTime();
        TrainingPlan plan = seedPlan(planName);
        String uuidA = seedSchedule(planName, planned, "草稿 A", "卧推", 65, 8, 2);
        String uuidB = seedSchedule(planName, planned, "草稿 B", "深蹲", 75, 5, 2);

        try (SessionStage stage = openStage(plan)) {
            startSchedule(stage, uuidA, Mode.SAVE_DRAFT, null);
            TrainingApplicationService drafts = new TrainingApplicationService();
            String keyA = WorkoutLaunchContext.scheduled(scheduleByUuid(uuidA), today).draftKey();
            assertNotNull(drafts.loadDraft(keyA), "A 草稿应写入来源隔离开键");
            assertTrue(keyA.contains(uuidA));
            String keyB = WorkoutLaunchContext.scheduled(scheduleByUuid(uuidB), today).draftKey();
            assertNull(drafts.loadDraft(keyB), "B 不能读取 A 的草稿");

            Capture captureB = new Capture();
            startSchedule(stage, uuidB, Mode.CAPTURE_AND_SAVE, captureB);
            assertEquals("草稿 B", captureB.title.get(), "打开 B 时标题必须是 B");
            assertFalse(captureB.progress.get().contains("1/"),
                    "打开 B 不能恢复 A 的已完成组：" + captureB.progress.get());

            Capture captureA = new Capture();
            startSchedule(stage, uuidA, Mode.CAPTURE_AND_SAVE, captureA);
            assertEquals("草稿 A", captureA.title.get());
            assertTrue(captureA.progress.get().contains("1/"),
                    "重新打开 A 应恢复草稿进度：" + captureA.progress.get());

            TrainingPlan reloaded = loadPlan(planName);
            assertEquals(2, reloaded.getSessions().size());
            assertNotNull(findBySource(reloaded.getSessionsByDate(today), uuidA));
            assertNotNull(findBySource(reloaded.getSessionsByDate(today), uuidB));
        }
    }

    private record SessionStage(Stage stage, Scene scene, MainView view) implements AutoCloseable {
        @Override
        public void close() {
            try {
                callOnFx(() -> { stage.close(); return null; });
            } catch (Exception ignored) {
            }
        }
    }

    private static SessionStage openStage(TrainingPlan plan) throws Exception {
        SessionStage stage = callOnFx(() -> {
            VolumeCalculator volume = new VolumeCalculator();
            IntensityCalculator intensity = new IntensityCalculator();
            FatigueEstimator fatigue = new FatigueEstimator();
            InjuryRiskAnalyzer risk = new InjuryRiskAnalyzer(volume, intensity, fatigue);
            ProgressAnalyzer progress = new ProgressAnalyzer(intensity, fatigue);
            PlanScoringService scoring = new PlanScoringService(volume, intensity, fatigue, risk);
            TrainingSuggestionEngine suggestion = new TrainingSuggestionEngine(volume, intensity, fatigue, progress);
            MainView view = new MainView(plan, scoring, progress, fatigue, suggestion, risk);
            Stage window = new Stage();
            Scene scene = new Scene(view, 1400, 900);
            window.setScene(scene);
            window.show();
            view.showPage("plan");
            return new SessionStage(window, scene, view);
        });
        Thread.sleep(800);
        return stage;
    }

    private static void startSchedule(SessionStage stage, String uuid, Mode mode, Capture capture)
            throws Exception {
        callOnFx(() -> {
            TableView<PlanTableView.ScheduleRow> table = scheduleTable(stage.scene);
            PlanTableView.ScheduleRow row = table.getItems().stream()
                    .filter(item -> uuid.equals(item.uuid())).findFirst().orElseThrow();
            table.getSelectionModel().select(row);
            Button start = findButton(stage.scene, LANG.getString("training4.start"));
            assertNotNull(start, "日程详情应提供开始训练按钮");
            pump(start, mode, capture);
            return null;
        });
    }

    private static void startFree(SessionStage stage, Mode mode) throws Exception {
        callOnFx(() -> {
            Button start = (Button) stage.scene.lookup("#record-start-live");
            assertNotNull(start, "记录页应提供开始训练按钮");
            pump(start, mode, null);
            return null;
        });
    }

    @SuppressWarnings("unchecked")
    private static TableView<PlanTableView.ScheduleRow> scheduleTable(Scene scene) {
        for (Node node : scene.getRoot().lookupAll(".table-view")) {
            if (node instanceof TableView<?> table && !table.getItems().isEmpty()
                    && table.getItems().get(0) instanceof PlanTableView.ScheduleRow) {
                return (TableView<PlanTableView.ScheduleRow>) table;
            }
        }
        throw new AssertionError("找不到日程表");
    }

    private static Button findButton(Scene scene, String text) {
        for (Node node : scene.getRoot().lookupAll(".button")) {
            if (node instanceof Button button && button.isVisible() && button.getText() != null
                    && button.getText().equals(text)) {
                return button;
            }
        }
        return null;
    }

    /**
     * 模态对话框泵：Timeline 只负责观察，真正的按钮点击用 Platform.runLater，
     * 避开 JavaFX「动画/布局处理中禁止 showAndWait」的限制。
     */
    /** 后台轮询 + Platform.runLater 驱动模态对话框；点击不在动画/布局回调里执行。 */
    private static void pump(Button trigger, Mode mode, Capture capture) {
        AtomicInteger step = new AtomicInteger(0);
        AtomicBoolean stopped = new AtomicBoolean(false);
        Thread driver = new Thread(() -> {
            while (!stopped.get()) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException interrupted) {
                    return;
                }
                Platform.runLater(() -> pumpTick(step, mode, capture));
            }
        }, "gui-dialog-pump");
        driver.setDaemon(true);
        driver.start();
        try {
            trigger.fire();
        } finally {
            stopped.set(true);
            driver.interrupt();
        }
    }

    private static void pumpTick(AtomicInteger step, Mode mode, Capture capture) {
        for (Window window : new ArrayList<>(Window.getWindows())) {
            if (!window.isShowing() || window.getScene() == null) {
                continue;
            }
            if (!(window.getScene().getRoot() instanceof DialogPane pane)) {
                continue;
            }
            Button save = (Button) pane.lookup("#focus-save");
            if (save != null) {
                if (step.get() == 0) {
                    if (capture != null) {
                        Label title = (Label) pane.lookup(".label-dialog-title");
                        Label progress = (Label) pane.lookup(".focus-progress");
                        capture.title.set(title == null ? "" : title.getText());
                        capture.progress.set(progress == null ? "" : progress.getText());
                    }
                    Button complete = (Button) pane.lookup("#focus-complete-set");
                    step.set(1);
                    if (complete != null) {
                        complete.fire();
                    }
                    return;
                }
                if (step.get() == 1) {
                    step.set(2);
                    if (mode == Mode.SAVE_DRAFT) {
                        Button exit = (Button) pane.lookup("#focus-exit");
                        if (exit != null) {
                            exit.fire();
                        }
                    } else {
                        save.fire();
                    }
                    return;
                }
                continue;
            }
            String draftText = LANG.getString("focus.exit.save.draft");
            Button first = null;
            Button draft = null;
            for (Node node : pane.lookupAll(".button")) {
                if (!(node instanceof Button button) || !button.isVisible()) continue;
                if (first == null) first = button;
                if (draftText.equals(button.getText())) draft = button;
            }
            Button chosen = draft != null ? draft : first;
            if (chosen != null) {
                chosen.fire();
            }
            return;
        }
    }

    private static TrainingPlan seedPlan(String planName) {
        TrainingPlan plan = new TrainingPlan(planName);
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        plan.addExercise(new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
        plan.setPlannedSets("卧推", List.of(new model.TrainingSet(40, 10)));
        plan.setPlannedSets("深蹲", List.of(new model.TrainingSet(50, 10)));
        new DatabaseTrainingPlanStorage().savePlanDefinition(plan);
        return plan;
    }

    private static String seedSchedule(String planName, LocalDate date, String name, String exercise,
                                       double weight, int reps, int sets) {
        String prescription = PlanSnapshotCodec.encodeWorkout(
                new PlanSnapshotCodec.WorkoutPrescription("pv-1", planName, name, "push", null,
                        List.of(new PlanSnapshotCodec.ExercisePrescription(exercise, "CHEST",
                                "WEIGHTED", java.util.stream.IntStream.range(0, sets)
                                .mapToObj(i -> new PlanSnapshotCodec.SetPrescription(weight, reps,
                                        null, null, 90, false, false))
                                .toList()))));
        List<PlannedWorkoutStore.PlannedExercise> legacy = List.of(
                new PlannedWorkoutStore.PlannedExercise(exercise, sets, reps, 0, weight));
        return Database.inTransaction(connection -> PlannedWorkoutStore.insertScheduled(connection,
                new PlannedWorkoutStore.NewScheduledWorkout(planName, date, name, "push", "pv-1",
                        prescription, legacy, PlannedWorkoutStore.STATE_PLANNED)), "seed schedule");
    }

    private static PlannedWorkoutStore.ScheduledWorkout scheduleByUuid(String uuid) {
        return PlannedWorkoutStore.findByUuid(uuid).orElseThrow();
    }

    private static TrainingPlan loadPlan(String planName) {
        TrainingPlan plan = new TrainingPlan(planName);
        new TrainingSessionStorage().loadAllSessions(plan);
        return plan;
    }

    private static TrainingSession findBySource(List<TrainingSession> sessions, String uuid) {
        return sessions.stream().filter(session -> uuid.equals(session.getSourceWorkoutUuid()))
                .findFirst().orElse(null);
    }

    private static <T> T callOnFx(Callable<T> action) throws Exception {
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                result.set(action.call());
            } catch (Throwable failure) {
                error.set(failure);
            } finally {
                latch.countDown();
            }
        });
        assertTrue(latch.await(90, TimeUnit.SECONDS), "JavaFX 操作超时");
        if (error.get() != null) {
            throw new AssertionError(error.get());
        }
        return result.get();
    }
}