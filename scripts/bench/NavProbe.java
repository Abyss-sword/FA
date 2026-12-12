import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.TabPane;
import javafx.scene.Parent;
import javafx.stage.Stage;
import javafx.util.Duration;
import model.TrainingPlan;
import service.*;
import storage.Database;
import storage.MemoryTrainingPlanStorage;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * M2 导航切换测量：在真实 JavaFX 工具包中切换 5 个一级页面并强制 CSS/layout，记录 UI 线程耗时。
 *
 * <p>口径：TabPane 选择 + applyCss + layout 的同步耗时；不含后台报表生成/动画帧等待（在报告中标明）。
 * 需由 scripts/bench/Measure-Nav.ps1 以隔离数据目录与 JavaFX module-path 启动。</p>
 */
public class NavProbe {

    private static final int CYCLES = 10;

    public static void main(String[] args) throws Exception {
        Database.initialize();
        CountDownLatch ready = new CountDownLatch(1);
        Platform.startup(ready::countDown);
        if (!ready.await(15, TimeUnit.SECONDS)) {
            System.err.println("JavaFX toolkit startup timeout");
            System.exit(2);
        }
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
                VolumeCalculator volume = new VolumeCalculator();
                IntensityCalculator intensity = new IntensityCalculator();
                FatigueEstimator fatigue = new FatigueEstimator();
                ProgressAnalyzer progress = new ProgressAnalyzer(intensity, fatigue);
                InjuryRiskAnalyzer risk = new InjuryRiskAnalyzer(volume, intensity, fatigue);
                PlanScoringService scoring = new PlanScoringService(volume, intensity, fatigue, risk);
                TrainingSuggestionEngine suggestions = new TrainingSuggestionEngine(volume, intensity,
                        fatigue, progress);
                ui.MainView main = new ui.MainView(plan, scoring, progress, fatigue, suggestions, risk);
                Stage stage = new Stage();
                Scene scene = new Scene(main, 1440, 900);
                stage.setScene(scene);
                stage.show();
                PauseTransition settle = new PauseTransition(Duration.seconds(2.0));
                settle.setOnFinished(event -> {
                    try {
                        measure(scene, main, args);
                    } catch (Throwable t) {
                        error.set(t);
                    } finally {
                        done.countDown();
                    }
                });
                settle.play();
            } catch (Throwable t) {
                error.set(t);
                done.countDown();
            }
        });
        done.await(120, TimeUnit.SECONDS);
        if (error.get() != null) {
            error.get().printStackTrace();
        }
        Platform.exit();
        System.exit(error.get() == null ? 0 : 1);
    }

    private static void measure(Scene scene, ui.MainView main, String[] args) throws Exception {
        Field field = ui.MainView.class.getDeclaredField("centerTabs");
        field.setAccessible(true);
        TabPane tabs = (TabPane) field.get(main);
        Parent root = scene.getRoot();
        List<Long> samplesNanos = new ArrayList<>();
        for (int cycle = 0; cycle < CYCLES; cycle++) {
            for (int target = 0; target < tabs.getTabs().size(); target++) {
                if (tabs.getSelectionModel().getSelectedIndex() == target) {
                    continue;
                }
                long start = System.nanoTime();
                tabs.getSelectionModel().select(target);
                root.applyCss();
                root.layout();
                samplesNanos.add(System.nanoTime() - start);
            }
        }
        Collections.sort(samplesNanos);
        double p50 = percentile(samplesNanos, 50);
        double p95 = percentile(samplesNanos, 95);
        String json = "{\n  \"name\": \"nav-switch\",\n  \"samples\": " + samplesNanos.size()
                + ",\n  \"p50Ms\": " + round(p50) + ",\n  \"p95Ms\": " + round(p95)
                + ",\n  \"cycles\": " + CYCLES + ",\n  \"method\": \"TabPane.select+applyCss+layout\"\n}";
        Path out = Path.of(args.length > 0 ? args[0] : "target/bench/nav-latest.json");
        Files.createDirectories(out.getParent());
        Files.writeString(out, json);
        System.out.println("NAV_TABS=" + tabs.getTabs().size());
        System.out.println("NAV_SAMPLES=" + samplesNanos.size());
        System.out.println("NAV_P50_MS=" + round(p50));
        System.out.println("NAV_P95_MS=" + round(p95));
        System.out.println("NAV_JSON=" + out.toAbsolutePath());
    }

    private static double percentile(List<Long> sorted, double percentile) {
        if (sorted.isEmpty()) {
            return 0;
        }
        double rank = (percentile / 100.0) * (sorted.size() - 1);
        int lower = (int) Math.floor(rank);
        int upper = (int) Math.ceil(rank);
        double weight = rank - lower;
        double result = sorted.get(lower) * (1 - weight) + sorted.get(upper) * weight;
        return result / 1_000_000.0;
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}