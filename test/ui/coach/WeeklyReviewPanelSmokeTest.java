package ui.coach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import intelligence.nutrition.ReviewBasis;
import intelligence.nutrition.WeeklyReview;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import model.BodyMeasurement;
import model.DietEntry;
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
import org.junit.jupiter.api.io.TempDir;
import service.PlannedWorkoutStore;
import storage.BodyDataStorage;
import storage.Database;
import storage.DietStorage;
import util.LanguageManager;
import util.StoragePaths;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * M3 收口 UI 冒烟：在真实 JavaFX 工具包中构造「本周周报」面板。
 *
 * <p>覆盖两条诚实化路径：没有训练记录时显示「本周无训练记录」且不把缺失当 0；
 * 有训练/计划/饮食/体重数据时显示实际工作组、计划完成率与建议。
 * 无 JavaFX 显示环境时按既有约定跳过（assumeTrue）。</p>
 */
class WeeklyReviewPanelSmokeTest {

    @TempDir
    static Path tempDir;

    private static boolean fxReady;

    @BeforeAll
    static void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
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
        try {
            fxReady = latch.await(15, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            fxReady = false;
        }
    }

    @AfterAll
    static void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("无数据：显示本周无训练记录与缺失说明，不显示 0，记录入口可点击")
    void emptyPlanShowsMissingState() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过周报面板冒烟测试");
        runOnFxThread(() -> {
            TrainingPlan plan = new TrainingPlan("周报空数据-" + System.nanoTime());
            AtomicReference<String> openTraining = new AtomicReference<>();
            WeeklyReviewPanel panel = new WeeklyReviewPanel(plan, null, () -> { });
            panel.setOpenTrainingAction(() -> openTraining.set("opened"));
            VBox root = panel.getView();
            Scene scene = new Scene(root, 1100, 700);
            root.applyCss();
            root.layout();

            WeeklyReview review = panel.getLastReview();
            assertNotNull(review, "刷新后应生成周报结果（无数据也要有结论）");
            assertEquals(0, review.sessionCount(), "空计划不应有训练会话");
            String texts = allText(root);
            assertTrue(texts.contains(text("coach.weekly.empty.title")),
                    "无训练时应显示「本周无训练记录」：" + texts);
            assertTrue(texts.contains(text("coach.common.value.unavailable")),
                    "缺失数字应显示占位符而不是 0");
            Button record = findButton(root, text("coach.weekly.record"));
            assertNotNull(record, "应保留记录训练入口按钮");
            record.fire();
            assertEquals("opened", openTraining.get(), "记录入口应触发注入的动作");
            assertTrue(root.lookupAll(".fa-metric-card").size() >= 5, "应显示周报指标卡");
            assertNotNull(scene.getRoot());
        });
    }

    @Test
    @DisplayName("有数据：实际/计划工作组、完成率、饮食与体重趋势来自真实仓储")
    void seededDataShowsMetrics() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过周报面板冒烟测试");
        runOnFxThread(() -> {
            LocalDate today = LocalDate.now();
            TrainingPlan plan = new TrainingPlan("周报数据-" + System.nanoTime());
            Exercise bench = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
            plan.addExercise(bench);
            TrainingSession session = new TrainingSession(today);
            List<TrainingSet> sets = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                sets.add(new TrainingSet(60.0, 8));
            }
            session.addRecord(new TrainingRecord(bench, sets, 8, 0));
            session.setStatus(TrainingSession.STATUS_COMPLETED);
            plan.addSession(session);

            // 窗口之前的真实历史：用于验证 PR 只与窗口前历史比较
            TrainingSession history = new TrainingSession(today.minusDays(10));
            List<TrainingSet> historySets = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                historySets.add(new TrainingSet(55.0, 8));
            }
            history.addRecord(new TrainingRecord(bench, historySets, 8, 0));
            history.setStatus(TrainingSession.STATUS_COMPLETED);
            plan.addSession(history);

            // 计划日程：3 个工作组，与已完成一致 → 完成率 100%
            PlannedWorkoutStore.save(plan.getName(), List.of(
                    new PlannedWorkoutStore.PlannedWorkout(today, "推力日", "push", List.of(
                            new PlannedWorkoutStore.PlannedExercise("卧推", 3, 8, 8.0, 60.0)))));

            DietStorage dietStorage = new DietStorage();
            for (int i = 0; i < 3; i++) {
                dietStorage.addEntry(DietEntry.newEntry(today.minusDays(i), "早餐", "燕麦",
                        300, 12, 45, 6, DietEntry.BASIS_TOTAL, null, DietEntry.COMPLETE,
                        DietEntry.PROVENANCE_MANUAL));
            }
            BodyDataStorage bodyStorage = new BodyDataStorage();
            for (int i = 4; i >= 0; i--) {
                BodyMeasurement measurement = new BodyMeasurement(today.minusDays(i));
                measurement.setWeight(80.0 - i * 0.1);
                bodyStorage.saveBodyData(measurement);
            }

            WeeklyReviewPanel panel = new WeeklyReviewPanel(plan, () -> { });
            panel.setBasis(ReviewBasis.ROLLING_7D);
            panel.refresh();
            VBox root = panel.getView();
            Scene scene = new Scene(root, 1100, 700);
            root.applyCss();
            root.layout();

            WeeklyReview review = panel.getLastReview();
            assertNotNull(review, "有数据时应生成周报");
            assertEquals(1, review.sessionCount(), "窗口内应统计 1 次训练");
            assertEquals(3, review.workingSetCount(), "应统计 3 个已完成工作组");
            assertEquals(Integer.valueOf(3), review.plannedWorkingSetCount(), "应读到计划工作组");
            assertEquals(1.0, review.plannedCompletionRatio(), 0.0001, "完成率应为 100%");
            assertTrue(review.volumeKg() != null && review.volumeKg() > 0, "应计算训练量");
            assertTrue(review.diet().recordedDays() >= 3, "应读到饮食记录");
            assertTrue(review.newPersonalRecordCount() >= 1,
                    "窗口前有 55kg 历史时 60kg 应计为 PR");
            assertTrue(review.algorithmVersion().contains("ALG-05"), "应携带算法版本");
            String texts = allText(root);
            assertTrue(texts.contains(text("coach.weekly.metric.sets")), "应显示工作组指标：" + texts);
            assertTrue(texts.contains(text("coach.weekly.metric.completion")), "应显示完成率指标");
            assertTrue(texts.contains("卧推"), "PR 明细应包含动作名称");
            assertTrue(texts.contains(review.algorithmVersion()), "应显示算法版本");
            assertTrue(findButton(root, text("coach.weekly.record")) != null, "应保留记录入口");
            assertNotNull(scene.getRoot());
        });
    }

    @Test
    @DisplayName("语言切换：updateTexts 后标题与下拉框文案切到英文并可切回")
    void updateTextsFollowsLanguage() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过周报面板冒烟测试");
        runOnFxThread(() -> {
            TrainingPlan plan = new TrainingPlan("周报语言-" + System.nanoTime());
            WeeklyReviewPanel panel = new WeeklyReviewPanel(plan, () -> { });
            VBox root = panel.getView();
            Scene scene = new Scene(root, 1100, 700);
            root.applyCss();
            root.layout();
            LanguageManager languageManager = LanguageManager.getInstance();
            LanguageManager.Language previous = languageManager.getCurrentLanguage();
            try {
                languageManager.setCurrentLanguage(LanguageManager.Language.ENGLISH);
                panel.updateTexts();
                root.applyCss();
                root.layout();
                String english = allText(root);
                assertTrue(english.contains(languageManager.getString("coach.weekly.title")),
                        "英文界面应显示英文标题：" + english);
                assertTrue(!english.contains("本周无训练记录"),
                        "英文界面不应残留中文空状态文案");
                boolean basisConverted = false;
                for (Node node : root.lookupAll(".combo-box")) {
                    if (node instanceof ComboBox<?> combo
                            && combo.getValue() instanceof ReviewBasis basis) {
                        assertEquals(languageManager.getString("coach.weekly.basis." + basis.name()),
                                converterText(combo, basis), "下拉框应使用当前语言文案");
                        basisConverted = true;
                    }
                }
                assertTrue(basisConverted, "应存在统计口径下拉框");
            } finally {
                languageManager.setCurrentLanguage(previous);
                panel.updateTexts();
            }
            assertNotNull(scene.getRoot());
        });
    }

    private static void runOnFxThread(Runnable body) throws Exception {
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                body.run();
            } catch (Throwable t) {
                error.set(t);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS), "JavaFX 线程任务超时");
        if (error.get() != null) {
            throw new AssertionError("周报面板冒烟失败", error.get());
        }
    }

    private static String allText(Parent root) {
        StringBuilder builder = new StringBuilder();
        for (Node node : root.lookupAll(".label")) {
            if (node instanceof Label label && label.getText() != null) {
                builder.append(label.getText()).append('\n');
            }
        }
        return builder.toString();
    }

    private static Button findButton(Parent root, String labelText) {
        for (Node node : root.lookupAll(".button")) {
            if (node instanceof Button button && labelText.equals(button.getText())) {
                return button;
            }
        }
        return null;
    }

    /** 读取 ComboBox 转换器对指定值的展示文本（避免通配符捕获，用原始类型桥接）。 */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static String converterText(ComboBox<?> combo, Object value) {
        javafx.util.StringConverter converter = ((ComboBox) combo).getConverter();
        return converter == null ? null : converter.toString(value);
    }

    private static String text(String key) {
        return LanguageManager.getInstance().getString(key);
    }
}