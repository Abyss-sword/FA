package ui;

import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.chart.LineChart;
import model.BodyMeasurement;
import model.TrainingPlan;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import util.StoragePaths;

import java.time.LocalDate;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** 进展页：体重纵轴不会把小波动放大；有数据时出指标卡和折线，没数据时出空状态。 */
class BodyDataViewTest {

    private static boolean fxReady;

    @BeforeAll
    static void startToolkit() throws Exception {
        // 视图会读语言与单位偏好，这会初始化数据目录（并做启动备份）；必须先指到测试目录，
        // 否则会落到真实的 %APPDATA%\FitnessAnalyzer（AGENT.md §8.13）
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY,
                new java.io.File("target/body-view-test-data").getAbsolutePath());
        StoragePaths.resetForTesting();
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

    @Test
    @DisplayName("0.2 的体重波动只占纵轴的一小段")
    void smallFluctuationIsNotStretched() {
        double[] range = BodyDataView.weightRange(72.4, 72.6, null);
        double span = range[1] - range[0];
        assertTrue(span >= BodyDataView.MIN_WEIGHT_SPAN, "纵轴跨度不应小于最小跨度，实际=" + span);
        assertTrue(0.2 / span <= 0.06, "0.2 的波动不应超过图高的 6%，实际占比=" + (0.2 / span));
        assertTrue(range[0] <= 72.4 && range[1] >= 72.6, "范围必须包含全部数据");
        assertTrue(range[0] > 0, "纵轴不从 0 开始，否则趋势会被压成一条平线");
    }

    @Test
    @DisplayName("纵轴范围包含目标值，大跨度时刻度变粗")
    void rangeCoversTargetAndScalesTicks() {
        double[] withTarget = BodyDataView.weightRange(78.0, 80.0, 70.0);
        assertTrue(withTarget[0] <= 70.0 && withTarget[1] >= 80.0, "范围必须包含目标值");
        assertEquals(2.0, withTarget[2], 1e-9, "10 左右的跨度用 2 的刻度");
        double[] wide = BodyDataView.weightRange(60.0, 95.0, null);
        assertEquals(10.0, wide[2], 1e-9, "很大的跨度用 10 的刻度");
        assertEquals(0.0, withTarget[0] % withTarget[2], 1e-9, "下限对齐到刻度");
    }

    @Test
    @DisplayName("有记录：出指标卡和体重折线；主按钮只有一个")
    void buildsCardsAndChart() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过");
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                TrainingPlan plan = new TrainingPlan("进展测试");
                for (int i = 4; i >= 0; i--) {
                    BodyMeasurement item = new BodyMeasurement(LocalDate.of(2026, 11, 30).minusDays(i * 3L));
                    item.setWeight(72.6 - i * 0.2);
                    item.setBodyFatPercentage(17.0 + i * 0.1);
                    plan.getBodyDataManager().addMeasurement(item);
                }
                BodyMeasurement target = new BodyMeasurement(LocalDate.of(2027, 2, 1));
                target.setWeight(70.0);
                plan.getBodyDataManager().setTargetMeasurement(target);

                Parent root = (Parent) new BodyDataView(plan, actions()).createView();
                new Scene(root, 1200, 800);
                root.applyCss();
                root.layout();
                assertEquals(2, root.lookupAll(".fa-metric-card").size(), "只为有数据的指标出卡（体重、体脂率）");
                LineChart<?, ?> chart = (LineChart<?, ?>) root.lookup("#body-weight-chart");
                assertNotNull(chart, "应有体重折线图");
                assertEquals(2, chart.getData().size(), "体重一条线 + 目标一条线");
                assertEquals(5, chart.getData().get(0).getData().size(), "5 次体重记录对应 5 个点");
                assertEquals(1, root.lookupAll(".button-primary").size(), "这一页只有一个主按钮");
                assertNull(root.lookup(".fa-empty-state"), "有数据时不显示空状态");
            } catch (Throwable t) {
                error.set(t);
            } finally {
                latch.countDown();
            }
        });
        assertTrue(latch.await(30, TimeUnit.SECONDS));
        if (error.get() != null) {
            throw new AssertionError(error.get());
        }
    }

    @Test
    @DisplayName("没有记录：显示空状态和一个能直接开始的按钮")
    void emptyPlanShowsEmptyState() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过");
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                Parent root = (Parent) new BodyDataView(new TrainingPlan("空计划"), actions()).createView();
                new Scene(root, 1200, 800);
                root.applyCss();
                root.layout();
                assertNotNull(root.lookup(".fa-empty-state"), "没有记录时应显示空状态");
                assertNull(root.lookup("#body-weight-chart"), "没有记录时不画图");
                assertEquals(0, root.lookupAll(".fa-metric-card").size(), "没有记录时不出指标卡，不补 0");
            } catch (Throwable t) {
                error.set(t);
            } finally {
                latch.countDown();
            }
        });
        assertTrue(latch.await(30, TimeUnit.SECONDS));
        if (error.get() != null) {
            throw new AssertionError(error.get());
        }
    }

    private static BodyDataView.Actions actions() {
        Runnable none = () -> { };
        return new BodyDataView.Actions(none, none, none, none, none, none, none, none, none);
    }
}
