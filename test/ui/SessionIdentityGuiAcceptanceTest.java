package ui;

import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DatePicker;
import javafx.scene.control.DialogPane;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.stage.Stage;
import javafx.stage.Window;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import service.FatigueEstimator;
import service.InjuryRiskAnalyzer;
import service.IntensityCalculator;
import service.PlanScoringService;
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
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * V20 会话身份 GUI 专项验收：通过真实 MainView 记录页 + 编辑对话框修改同日三个来源会话，
 * 验证按 uuid 精确定位、改期不合并、来源/计划日期/实际时间/组级证据保留。
 */
class SessionIdentityGuiAcceptanceTest {

    private static final LanguageManager LANG = LanguageManager.getInstance();
    private static Path dataDir;
    private static boolean fxReady;

    @BeforeAll
    static void setUp() throws Exception {
        dataDir = Files.createTempDirectory("fa-session-gui-");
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

    @Test
    @DisplayName("GUI：同日三个来源会话分别编辑，专业会话改期保留来源/计划日期/时间/组证据")
    void editsThreeSameDaySessionsThroughRealDialog() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示");
        LocalDate base = LocalDate.now().minusDays(1);
        LocalDate movedDate = base.plusDays(3);
        String planName = "GUI 身份编辑" + System.nanoTime();
        TrainingPlan plan = seedPlan(planName);
        TrainingSession professionalA = session(plan, base, "专业 A", "client-gui-a", "uuid-gui-a",
                "src-gui-a", 2, base.minusDays(2), 60, true);
        TrainingSession professionalB = session(plan, base, "专业 B", "client-gui-b", "uuid-gui-b",
                "src-gui-b", 1, base, 70, false);
        TrainingSession freeC = session(plan, base, "自由 C", "client-gui-c", "uuid-gui-c",
                null, 0, null, 40, false);
        TrainingSessionStorage storage = new TrainingSessionStorage();
        assertTrue(storage.saveSessionIdempotent(plan, professionalA) > 0);
        assertTrue(storage.saveSessionIdempotent(plan, professionalB) > 0);
        assertTrue(storage.saveSessionIdempotent(plan, freeC) > 0);

        try (SessionStage stage = openStage(plan)) {
            awaitRows(stage, base, 3);
            // A：改日期（不合并其他来源，保留来源/计划日期/时间/组证据）
            editSession(stage, "uuid-gui-a", movedDate, "专业 A 改期");
            // B：同日改标题（日期不变）
            editSession(stage, "uuid-gui-b", base, "专业 B 改标题");
            // C：同日自由会话改标题（证明同日多条可独立编辑）
            editSession(stage, "uuid-gui-c", base, "自由 C 改标题");

            TrainingPlan reloaded = loadPlan(planName);
            assertEquals(3, reloaded.getSessions().size(), "三条会话必须仍是三条，不能合并或重复");
            TrainingSession a = reloaded.findSessionByUuid("uuid-gui-a");
            assertNotNull(a);
            assertEquals(movedDate, a.getDate(), "编辑后的日期必须落在修改后的那一天");
            assertEquals("专业 A 改期", a.getTitle());
            assertEquals("src-gui-a", a.getSourceWorkoutUuid(), "改期必须保留来源日程");
            assertEquals(2, a.getSourcePrescriptionRevision());
            assertEquals(base.minusDays(2), a.getSourcePlannedDate(), "计划日期与训练日期分开保留");
            assertEquals("2026-03-01T08:00:00Z", a.getLocalStartedAt(), "实际开始时间保留");
            assertEquals("2026-03-01T09:00:00Z", a.getEndedAt(), "实际结束时间保留");
            assertEquals("Asia/Shanghai", a.getZoneId());
            TrainingRecord record = a.getRecords().get(0);
            assertEquals("rec-uuid-gui-a", record.getUuid(), "记录身份保留");
            TrainingSet set = record.getSets().get(0);
            assertEquals("set-uuid-gui-a", set.getUuid(), "组级证据 uuid 保留");
            assertEquals("set-client-gui-a", set.getClientId());
            assertEquals(2, set.getRevision());
            assertEquals("2026-03-01T08:30:00Z", set.getCompletedAt());
            assertEquals(TrainingSet.STATE_COMPLETED, set.getState());
            assertEquals(60.0, set.getWeight(), 1e-9);

            TrainingSession b = reloaded.findSessionByUuid("uuid-gui-b");
            assertEquals(base, b.getDate(), "同日其他专业会话日期不得被改动");
            assertEquals("专业 B 改标题", b.getTitle());
            assertEquals(70.0, b.getRecords().get(0).getSets().get(0).getWeight(), 1e-9,
                    "同日其他专业会话不得被合并/覆盖");
            TrainingSession c = reloaded.findSessionByUuid("uuid-gui-c");
            assertEquals(base, c.getDate());
            assertEquals("自由 C 改标题", c.getTitle());
            assertNull(c.getSourceWorkoutUuid());
            assertEquals(40.0, c.getRecords().get(0).getSets().get(0).getWeight(), 1e-9);

            // 内存模型已同步到编辑后对象（记录页仍显示 3 条）。
            List<String> shownTitles = callOnFx(() -> recordTable(stage.scene).getItems().stream()
                    .map(TrainingRecordRow::getTitle).toList());
            assertTrue(shownTitles.contains("专业 A 改期"));
            assertTrue(shownTitles.contains("专业 B 改标题"));
            assertTrue(shownTitles.contains("自由 C 改标题"));
            assertEquals(3, shownTitles.size(), "编辑后记录表仍应是三条，不出现重复");
        }
    }

    /** 等待记录页出现指定日期的 3 行（MainView 启动加载是后台线程）。 */
    private static void awaitRows(SessionStage stage, LocalDate date, int expected) throws Exception {
        for (int attempt = 0; attempt < 100; attempt++) {
            Integer count = callOnFx(() -> {
                if (stage.scene.lookup("#record-start-live") == null) {
                    stage.view.showPage("records");
                }
                try {
                    return (int) recordTable(stage.scene).getItems().stream()
                            .filter(row -> row.getSession() != null && date.equals(row.getSession().getDate()))
                            .count();
                } catch (AssertionError notReady) {
                    return -1;
                }
            });
            if (count != null && count == expected) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("记录页未加载出 " + expected + " 条同日会话");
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
            view.showPage("records");
            return new SessionStage(window, scene, view);
        });
        Thread.sleep(800);
        return stage;
    }

    /** 真实点击记录页「编辑」→ 在编辑对话框改日期/标题 → 确认，并自动关闭成功/错误提示。 */
    private static void editSession(SessionStage stage, String uuid, LocalDate newDate, String newTitle)
            throws Exception {
        AtomicBoolean stopped = new AtomicBoolean(false);
        Set<Window> handled = Collections.newSetFromMap(new IdentityHashMap<>());
        Thread pump = new Thread(() -> {
            while (!stopped.get()) {
                try {
                    Thread.sleep(80);
                } catch (InterruptedException interrupted) {
                    return;
                }
                Platform.runLater(() -> pumpDialogs(handled, newDate, newTitle));
            }
        }, "session-identity-dialog-pump");
        pump.setDaemon(true);
        pump.start();
        try {
            callOnFx(() -> {
                TableView<TrainingRecordRow> table = recordTable(stage.scene);
                TrainingRecordRow row = table.getItems().stream()
                        .filter(item -> item.getSession() != null && uuid.equals(item.getSession().getUuid()))
                        .findFirst().orElseThrow(() -> new AssertionError("记录页找不到会话 " + uuid));
                // 记录表是多选模式：先清空，否则会带着上一条选中，编辑按钮判定为多选并拒绝。
                table.getSelectionModel().clearSelection();
                table.getSelectionModel().select(row);
                Button edit = findButton(stage.scene, LANG.getString("btn.edit.training"));
                assertNotNull(edit, "记录页应有编辑按钮");
                edit.fire();
                return null;
            });
        } finally {
            stopped.set(true);
            pump.interrupt();
        }
        Thread.sleep(250);
    }

    private static void pumpDialogs(Set<Window> handled, LocalDate newDate, String newTitle) {
        for (Window window : new ArrayList<>(Window.getWindows())) {
            if (!window.isShowing() || handled.contains(window) || window.getScene() == null) {
                continue;
            }
            if (!(window.getScene().getRoot() instanceof DialogPane pane)) {
                continue;
            }
            handled.add(window);
            DatePicker picker = pane.lookup(".date-picker") instanceof DatePicker found ? found : null;
            if (picker != null) {
                if (newDate != null) {
                    picker.setValue(newDate);
                }
                if (newTitle != null) {
                    TextField title = titleField(pane);
                    if (title != null) {
                        title.setText(newTitle);
                    }
                }
            }
            Button ok = pane.lookupButton(ButtonType.OK) instanceof Button button ? button : null;
            if (ok == null) {
                for (Node node : pane.lookupAll(".button")) {
                    if (node instanceof Button button && button.isVisible() && !button.isDisabled()) {
                        ok = button;
                        break;
                    }
                }
            }
            if (ok != null) {
                ok.fire();
            }
            return;
        }
    }

    private static TextField titleField(DialogPane pane) {
        String prompt = LANG.getString("label.training.title.prompt");
        for (Node node : pane.lookupAll(".text-field")) {
            if (node instanceof TextField field && prompt.equals(field.getPromptText())) {
                return field;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static TableView<TrainingRecordRow> recordTable(Scene scene) {
        for (Node node : scene.getRoot().lookupAll(".table-view")) {
            if (node instanceof TableView<?> table && !table.getItems().isEmpty()
                    && table.getItems().get(0) instanceof TrainingRecordRow) {
                return (TableView<TrainingRecordRow>) table;
            }
        }
        throw new AssertionError("找不到训练记录表");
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

    private static TrainingPlan seedPlan(String planName) {
        TrainingPlan plan = new TrainingPlan(planName);
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        plan.addExercise(new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
        plan.setPlannedSets("卧推", List.of(new TrainingSet(40, 10)));
        new DatabaseTrainingPlanStorage().savePlanDefinition(plan);
        return plan;
    }

    private static TrainingSession session(TrainingPlan plan, LocalDate date, String title,
                                           String clientId, String uuid, String sourceUuid,
                                           int sourceRevision, LocalDate plannedDate, double weight,
                                           boolean withEvidence) {
        TrainingSession session = new TrainingSession(date, title);
        session.setClientId(clientId);
        session.setUuid(uuid);
        session.setStatus(TrainingSession.STATUS_COMPLETED);
        session.setSourceWorkoutUuid(sourceUuid);
        session.setSourcePrescriptionRevision(sourceRevision);
        session.setSourcePlannedDate(plannedDate);
        if (withEvidence) {
            session.setLocalStartedAt("2026-03-01T08:00:00Z");
            session.setEndedAt("2026-03-01T09:00:00Z");
            session.setZoneId("Asia/Shanghai");
        }
        TrainingSet set = new TrainingSet(weight, 8);
        if (withEvidence) {
            set.setUuid("set-uuid-gui-a");
            set.setClientId("set-client-gui-a");
            set.setRevision(2);
            set.setCompletedAt("2026-03-01T08:30:00Z");
        }
        TrainingRecord record = new TrainingRecord(plan.getExerciseByName("卧推"),
                List.of(set), 8.0, 0.0);
        if (withEvidence) {
            record.setUuid("rec-uuid-gui-a");
        }
        session.addRecord(record);
        return session;
    }

    private static TrainingPlan loadPlan(String planName) {
        TrainingPlan plan = new TrainingPlan(planName);
        new TrainingSessionStorage().loadAllSessions(plan);
        return plan;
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
        assertTrue(latch.await(120, TimeUnit.SECONDS), "JavaFX 操作超时");
        if (error.get() != null) {
            throw new AssertionError(error.get());
        }
        return result.get();
    }
}