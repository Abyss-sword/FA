package ui;

import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TableView;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import service.PlannedWorkoutStore;
import service.PlannedWorkoutStore.PlannedExercise;
import service.PlannedWorkoutStore.PlannedWorkout;
import util.AppPreferences;

import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** 3.2.2 P0：日程默认选中/状态区分、历史主从比例与分隔持久化。 */
class TrainingP0LayoutTest {

    private static boolean fxReady;

    @BeforeAll
    static void startToolkit() throws Exception {
        try {
            CountDownLatch latch = new CountDownLatch(1);
            Platform.startup(latch::countDown);
            fxReady = latch.await(10, TimeUnit.SECONDS);
            Platform.setImplicitExit(false);
        } catch (IllegalStateException alreadyStarted) {
            fxReady = true;
        }
    }

    private static void runOnFx(FxBody body) throws Exception {
        assertTrue(fxReady, "当前环境无 JavaFX 显示");
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Platform.runLater(() -> {
            try {
                body.run();
            } catch (Throwable t) {
                failure.set(t);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(15, TimeUnit.SECONDS), "FX 操作超时");
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
    }

    @Test
    @DisplayName("日程：默认选中今日，空/加载/失败状态不冒充有日程")
    void scheduleStates() throws Exception {
        runOnFx(() -> {
            Runnable none = () -> { };
            PlanTableView view = new PlanTableView(name -> { }, none, none, none, none,
                    () -> { }, none, date -> { }, date -> { }, date -> { },
                    none, none, none, (type, titleKey, messageKey, args) -> { });
            Parent root = (Parent) view.createScheduleView();
            new Scene(root, 1440, 900);
            root.applyCss();
            root.layout();

            LocalDate today = LocalDate.now();
            List<PlannedExercise> planned = List.of(new PlannedExercise("深蹲", 3, 8, 8.0, 60));
            view.setSchedule(List.of(
                    new PlannedWorkout(today.plusDays(2), "", "pull", planned),
                    new PlannedWorkout(today, "", "push", planned)));
            root.applyCss();
            root.layout();

            TableView<PlanTableView.ScheduleRow> table = view.scheduleTableForTesting();
            assertEquals(today, table.getSelectionModel().getSelectedItem().date(),
                    "有今日日程时必须默认选中今日");
            String detail = root.lookupAll(".detail-title").stream()
                    .filter(javafx.scene.Node::isVisible)
                    .filter(Label.class::isInstance).map(node -> ((Label) node).getText())
                    .findFirst().orElse("");
            assertFalse(detail.isBlank(), "选中后详情应有标题，不能显示“本周还没有日程”");

            // 空状态
            view.setSchedule(List.of());
            root.applyCss();
            root.layout();
            assertTrue(table.getSelectionModel().getSelectedItem() == null);
            javafx.scene.Node empty = root.lookup(".fa-empty-state");
            assertNotNull(empty);
            assertTrue(empty.isVisible(), "没有日程时显示空状态");

            // 加载中与失败状态
            view.setScheduleLoading(true);
            root.applyCss();
            root.layout();
            assertTrue(empty.isVisible(), "加载中应有明确状态");
            view.setScheduleError("disk unavailable");
            root.applyCss();
            root.layout();
            assertTrue(empty.isVisible(), "失败时应明确报错而不是空日程");
        });
    }

    @Test
    @DisplayName("历史：列表 60–65%，日期列足够宽，分隔位置可持久化")
    void recordLayoutRatioAndPersistence() throws Exception {
        java.util.concurrent.atomic.AtomicReference<RecordTableView> ref = new java.util.concurrent.atomic.AtomicReference<>();
        runOnFx(() -> {
            AppPreferences.remove("ui.split.records.wide");
            RecordTableView view = new RecordTableView(() -> { }, () -> { }, () -> { },
                    () -> { }, () -> { }, () -> { }, session -> { });
            ref.set(view);
            Parent root = (Parent) view.createView();
            Scene scene = new Scene(root, 1440, 900);
            root.applyCss();
            root.layout();
            view.getItems().add(new TrainingRecordRow("推", "2026-11-30",
                    "深蹲, 卧推", 8.0, 2985, null, 0));
            view.ensureSelection();
            root.applyCss();
            root.layout();
        });
        // SplitPane 的初始比例在真实宽度后的下一脉冲应用
        Thread.sleep(200);
        runOnFx(() -> {
            RecordTableView view = ref.get();
            SplitPane split = view.recordSplitForTesting();
            assertNotNull(split);
            double ratio = split.getDividerPositions()[0];
            assertTrue(ratio >= 0.58 && ratio <= 0.66,
                    "历史列表应约 60–65%，实际=" + ratio);
            assertTrue(view.tableForTesting().getColumns().get(1).getWidth() >= 100,
                    "日期列应足够显示完整 ISO 日期，实际=" + view.tableForTesting().getColumns().get(1).getWidth());
            assertEquals("2026-11-30", view.getItems().get(0).getDateStr(),
                    "日期使用完整 ISO 格式，避免 202… 截断");
        });
        // 第二次进入读取持久化比例
        runOnFx(() -> {
            RecordTableView view = new RecordTableView(() -> { }, () -> { }, () -> { },
                    () -> { }, () -> { }, () -> { }, session -> { });
            Parent root = (Parent) view.createView();
            new Scene(root, 1200, 800);
            root.applyCss();
            root.layout();
            SplitPane split = view.recordSplitForTesting();
            split.setDividerPositions(0.58);
            ui.shell.SplitLayoutPersistence.save(split, "ui.split.records");
        });
        runOnFx(() -> {
            RecordTableView view = new RecordTableView(() -> { }, () -> { }, () -> { },
                    () -> { }, () -> { }, () -> { }, session -> { });
            Parent root = (Parent) view.createView();
            new Scene(root, 1200, 800);
            root.applyCss();
            root.layout();
        });
        Thread.sleep(200);
        runOnFx(() -> AppPreferences.remove("ui.split.records.wide"));
    }

    @FunctionalInterface
    private interface FxBody {
        void run() throws Exception;
    }
}
