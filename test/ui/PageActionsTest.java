package ui;

import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import model.TrainingPlan;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;
import util.StoragePaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** 空状态里的按钮真的会触发动作：今日页「安排本周训练」、训练页「用计划生成器排日程」。 */
class PageActionsTest {

    private static boolean fxReady;

    @TempDir
    Path tempDir;

    @BeforeAll
    static void startToolkit() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        try {
            Platform.startup(latch::countDown);
            Platform.setImplicitExit(false);
        } catch (IllegalStateException already) {
            latch.countDown();
        } catch (Throwable noDisplay) {
            fxReady = false;
            return;
        }
        fxReady = latch.await(15, TimeUnit.SECONDS);
    }

    @BeforeEach
    void prepareData() throws Exception {
        Path data = tempDir.resolve("data");
        Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
    }

    @Test
    @DisplayName("今日页：本周没有安排时，「安排本周训练」按钮会执行回调（回归：曾经点了没有反应）")
    void todayArrangeWeekButtonFires() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过");
        AtomicInteger arranged = new AtomicInteger();
        runOnFx(() -> {
            Runnable none = () -> { };
            TodayView view = new TodayView(new TrainingPlan("今日测试"), new TodayView.Actions(
                    none, none, none, none, arranged::incrementAndGet, none, none, none, none,
                    TodayView.DraftSummary::none, TodayView.Summary::empty));
            Parent root = (Parent) view.getView();
            new Scene(root, 1200, 800);
            root.applyCss();
            root.layout();
            Button arrange = (Button) root.lookup("#today-week-arrange");
            assertNotNull(arrange, "本周没有安排时应显示「安排本周训练」按钮");
            arrange.fire();
        });
        assertEquals(1, arranged.get(), "点击后应执行一次安排动作");
    }

    @Test
    @DisplayName("训练计划页：没有日程时显示带按钮的空状态并隐藏空表格；有日程后恢复表格")
    void scheduleEmptyStateOffersAction() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过");
        AtomicInteger generated = new AtomicInteger();
        runOnFx(() -> {
            Runnable none = () -> { };
            PlanTableView view = new PlanTableView(name -> { }, none, none, none, none,
                    generated::incrementAndGet, none, date -> { }, date -> { }, date -> { },
                    none, none, none, (type, titleKey, messageKey, args) -> { });
            Parent root = (Parent) view.createScheduleView();
            new Scene(root, 1200, 800);
            root.applyCss();
            root.layout();
            view.setSchedule(List.of());

            javafx.scene.Node empty = root.lookup(".fa-empty-state");
            assertNotNull(empty, "应有日程空状态");
            assertTrue(empty.isVisible(), "没有日程时空状态可见");
            Button action = (Button) root.lookup("#plan-schedule-empty-action");
            assertNotNull(action, "空状态应带一个能直接开始的按钮");
            action.fire();
            assertEquals(1, generated.get(), "按钮应打开计划生成器");

            view.setSchedule(List.of(new service.PlannedWorkoutStore.PlannedWorkout(LocalDate.now(), "", "push",
                    List.of(new service.PlannedWorkoutStore.PlannedExercise("卧推", 3, 8, 8.0, 60)))));
            assertFalse(empty.isVisible(), "有日程后空状态应隐藏");
        });
    }

    private interface FxBody {
        void run() throws Exception;
    }

    private static void runOnFx(FxBody body) throws Exception {
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                body.run();
            } catch (Throwable t) {
                error.set(t);
            } finally {
                latch.countDown();
            }
        });
        assertTrue(latch.await(30, TimeUnit.SECONDS), "FX 线程执行超时");
        if (error.get() != null) {
            throw new AssertionError(error.get());
        }
    }
}
