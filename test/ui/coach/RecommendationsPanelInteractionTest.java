package ui.coach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import application.RecommendationCoordinator;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.layout.VBox;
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
import storage.Database;
import storage.RecommendationStorage;
import storage.TrainingSessionStorage;
import ui.AlertSink;
import util.LanguageManager;
import util.StoragePaths;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * M2 UI 交互冒烟：在真实 JavaFX 工具包中点击「生成建议」「忽略」，验证事件驱动链路与业务写入边界。
 *
 * <p>采纳需要 ConfirmDialog 模态确认，本测试不模拟模态窗；采纳的写入/审计语义由 M2ProposalFlowTest 覆盖。
 */
class RecommendationsPanelInteractionTest {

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

    private static TrainingPlan seedPlan() {
        TrainingPlan plan = new TrainingPlan("M2UI建议-" + System.nanoTime());
        Exercise bench = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        plan.addExercise(bench);
        TrainingSession history = new TrainingSession(LocalDate.now().minusDays(2));
        List<TrainingSet> sets = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            TrainingSet set = new TrainingSet(60, 8);
            set.setRir(2.0);
            set.setRpe(8.0);
            sets.add(set);
        }
        history.addRecord(new TrainingRecord(bench, sets, 8, 0));
        history.setStatus(TrainingSession.STATUS_COMPLETED);
        history.setClientId(java.util.UUID.randomUUID().toString());
        plan.addSession(history);
        try {
            new TrainingSessionStorage().saveSession(plan, history);
        } catch (RuntimeException ignored) {
        }
        PlannedWorkoutStore.save(plan.getName(), List.of(new PlannedWorkoutStore.PlannedWorkout(
                LocalDate.now().plusDays(2), "推力日", "push", List.of(
                new PlannedWorkoutStore.PlannedExercise("卧推", 3, 8, 8, 60)))));
        return plan;
    }

    private static Button findButton(Node root, String text) {
        for (Node node : root.lookupAll(".button")) {
            if (node instanceof Button button && text.equals(button.getText())) {
                return button;
            }
        }
        return null;
    }

    @Test
    @DisplayName("点击生成建议出现卡片；点击忽略不修改日程与 revision")
    void generateAndDismissButtonsDriveBusinessFlow() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过 UI 交互测试");
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                TrainingPlan plan = seedPlan();
                Scene[] sceneHolder = new Scene[1];
                Supplier<Scene> sceneSupplier = () -> sceneHolder[0];
                AlertSink alertSink = (type, titleKey, messageKey, args) -> { };
                RecommendationsPanel panel = new RecommendationsPanel(sceneSupplier, plan,
                        alertSink, () -> { });
                VBox root = panel.getView();
                Scene scene = new Scene(root, 1100, 700);
                sceneHolder[0] = scene;
                root.applyCss();
                root.layout();
                String generateText = LanguageManager.getInstance().getString("coach.rec.generate");
                Button generate = findButton(root, generateText);
                assertNotNull(generate, "应存在生成建议按钮");
                generate.fire();
                root.applyCss();
                root.layout();
                long cards = root.lookupAll(".panel").stream()
                        .filter(node -> node.getStyleClass().contains("panel")).count();
                assertTrue(cards >= 1, "生成后应出现建议卡：" + cards);

                long activeBefore = panelActiveCount();
                assertTrue(activeBefore >= 1);
                String dismissText = LanguageManager.getInstance().getString("coach.rec.dismiss");
                Button dismiss = null;
                for (Node node : root.lookupAll(".button")) {
                    if (node instanceof Button button && dismissText.equals(button.getText())) {
                        dismiss = button;
                        break;
                    }
                }
                assertNotNull(dismiss, "应存在忽略按钮");
                dismiss.fire();
                root.applyCss();
                root.layout();
                long activeAfter = panelActiveCount();
                assertEquals(activeBefore - 1, activeAfter, "忽略后 ACTIVE 建议减少 1");

                // 忽略不写业务数据：日程重量/revision 不变
                var scheduled = PlannedWorkoutStore.loadScheduled(plan.getName()).get(0);
                assertEquals(1L, scheduled.revision(), "忽略不递增 revision");
                assertEquals(60.0, scheduled.exercises().get(0).weight(), 0.0001);
                assertFalse(new RecommendationStorage().active(50).stream()
                        .anyMatch(row -> row.proposalId() != null && scheduled.uuid().equals(row.id())),
                        "日程未被写入");
            } catch (Throwable t) {
                error.set(t);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS), "UI 交互测试超时");
        assertNull(error.get(), error.get() == null ? "" : error.get().toString());
    }

    private static long panelActiveCount() {
        return new RecommendationCoordinator().listActive().size();
    }

    private static void assertNull(Object value, String message) {
        if (value != null) {
            throw new AssertionError(message);
        }
    }
}