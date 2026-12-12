import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.TabPane;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.Region;
import javafx.stage.Stage;
import javafx.stage.Window;
import model.BodyMeasurement;
import model.DietEntry;
import model.Exercise;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import service.FatigueEstimator;
import service.InjuryRiskAnalyzer;
import service.IntensityCalculator;
import service.PlanScoringService;
import service.PlannedWorkoutStore;
import service.ProgressAnalyzer;
import service.TrainingSuggestionEngine;
import service.VolumeCalculator;
import storage.DatabaseTrainingPlanStorage;
import storage.DietStorage;
import storage.MemoryTrainingPlanStorage;
import ui.MainView;
import util.LanguageManager;
import util.UIStyleManager;
import util.UiScale;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.PrintWriter;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 3.2 体验截图取证工具。
 *
 * <p>在真实 JavaFX 工具包内用隔离的合成数据构造主界面与常用浮层，按「语言 x 主题 x 尺寸/缩放 x 页面」
 * 逐一取图，并对每张图做像素级检查（唯一颜色数、亮度均值与标准差），任一默认尺寸的图被判为
 * 空白/黑屏即失败退出。所有图片写入指定目录并附 manifest.tsv / summary.txt。
 *
 * <p>必须用软件渲染运行（-Dprism.order=sw），并配合 Run-ExperienceCapture.ps1 使用；
 * 数据目录由调用方指向 target 下的临时目录，绝不触碰真实数据。
 */
public class ExperienceCapture {

    private static final List<Runnable> steps = new ArrayList<>();
    private static final List<String> rows = new ArrayList<>();
    private static Path out;
    private static MainView view;
    private static Scene scene;
    private static Stage stage;
    private static final UIStyleManager styles = UIStyleManager.getInstance();
    private static int total;
    private static int blank;
    private static int failed;
    private static volatile String current = "startup";

    public static void main(String[] args) throws Exception {
        out = Path.of(args[0]);
        Files.createDirectories(out);
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(12 * 60 * 1000L);
            } catch (InterruptedException e) {
                return;
            }
            System.out.println("CAPTURE_TIMEOUT at " + current);
            System.exit(3);
        }, "capture-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();

        CountDownLatchHolder latch = new CountDownLatchHolder();
        Platform.startup(latch.latch::countDown);
        Platform.setImplicitExit(false);
        latch.latch.await();
        Platform.runLater(() -> {
            try {
                plan();
                runStep(0);
            } catch (Throwable t) {
                t.printStackTrace();
                System.exit(2);
            }
        });
    }

    private static final class CountDownLatchHolder {
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
    }

    private static void runStep(int index) {
        if (index >= steps.size()) {
            finish();
            return;
        }
        try {
            steps.get(index).run();
        } catch (Throwable t) {
            failed++;
            rows.add("FAILED\t" + current + "\t" + t);
            t.printStackTrace();
        }
        Platform.runLater(() -> runStep(index + 1));
    }

    private static void plan() throws Exception {
        storage.Database.initialize();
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
        stage.setTitle("ExperienceCapture");
        stage.setWidth(1440);
        stage.setHeight(900);
        stage.show();
        styles.setMainScene(scene);

        // 等后台启动加载落地（训练会话/身体数据会从数据库重新载入）
        steps.add(() -> sleep(1200));

        String[][] langs = {{"zh", "CHINESE"}, {"en", "ENGLISH"}};
        String[][] themes = {{"day", "DAY_MODE"}, {"night", "NIGHT_MODE"}, {"cool", "COOL_TONE"}, {"warm", "WARM_TONE"}};
        String[] pages = {"today", "training", "diet", "progress", "coach"};

        for (String[] lang : langs) {
            steps.add(() -> LanguageManager.getInstance().setCurrentLanguage(LanguageManager.Language.valueOf(lang[1])));
            steps.add(() -> sleep(240));
            steps.add(() -> sleep(240));
            for (String[] theme : themes) {
                steps.add(() -> styles.setCurrentStyle(UIStyleManager.UIStyle.valueOf(theme[1])));
                steps.add(() -> sleep(240));
                steps.add(() -> UiScale.applyWithScale(scene, 100));
                for (String page : pages) {
                    steps.add(() -> showPage(page));
                    steps.add(() -> sleep(240));
                    steps.add(() -> capture(lang[0], theme[0], "1440x900", page, true));
                }
            }
        }

        // 小窗口 800x600（中英 x 深浅）：必须真的改舞台尺寸，而不是只改文件名
        steps.add(() -> resizeTo(800, 600));
        steps.add(() -> sleep(240));
        steps.add(() -> sleep(240));
        steps.add(() -> LanguageManager.getInstance().setCurrentLanguage(LanguageManager.Language.CHINESE));
        for (String[] theme : new String[][]{{"day", "DAY_MODE"}, {"night", "NIGHT_MODE"}}) {
            steps.add(() -> styles.setCurrentStyle(UIStyleManager.UIStyle.valueOf(theme[1])));
            steps.add(() -> UiScale.applyWithScale(scene, 100));
            for (String page : pages) {
                steps.add(() -> showPage(page));
                steps.add(() -> sleep(240));
                steps.add(() -> capture("zh", theme[0], "800x600", page, false));
            }
        }

        steps.add(() -> resizeTo(1440, 900));
        steps.add(() -> sleep(240));

        // 150% 缩放的 1280x800（深浅各一轮）
        steps.add(() -> resizeTo(1280, 800));
        steps.add(() -> sleep(240));
        for (String[] theme : new String[][]{{"day", "DAY_MODE"}, {"night", "NIGHT_MODE"}}) {
            steps.add(() -> styles.setCurrentStyle(UIStyleManager.UIStyle.valueOf(theme[1])));
            steps.add(() -> UiScale.applyWithScale(scene, 150));
            for (String page : pages) {
                steps.add(() -> showPage(page));
                steps.add(() -> sleep(240));
                steps.add(() -> capture("zh", theme[0] + "-150", "1280x800", page, false));
            }
        }
        steps.add(() -> UiScale.applyWithScale(scene, 100));
        steps.add(() -> resizeTo(1440, 900));
        steps.add(() -> sleep(240));

        // 4K（3840×2160）：验证极宽/极高窗口下壳层与页面不溢出（一语言一主题的五个一级页）
        steps.add(() -> LanguageManager.getInstance().setCurrentLanguage(LanguageManager.Language.CHINESE));
        steps.add(() -> styles.setCurrentStyle(UIStyleManager.UIStyle.DAY_MODE));
        steps.add(() -> UiScale.applyWithScale(scene, 100));
        steps.add(() -> resizeTo(3840, 2160));
        steps.add(() -> sleep(240));
        steps.add(() -> sleep(240));
        for (String page : pages) {
            steps.add(() -> showPage(page));
            steps.add(() -> sleep(240));
            steps.add(() -> capture("zh", "day", "3840x2160", page, false));
        }
        steps.add(() -> resizeTo(1440, 900));
        steps.add(() -> sleep(240));

        // 子页面：训练（计划/记录/动作库）与教练（概览/报告/深度分析/AI）
        steps.add(() -> LanguageManager.getInstance().setCurrentLanguage(LanguageManager.Language.CHINESE));
        steps.add(() -> styles.setCurrentStyle(UIStyleManager.UIStyle.DAY_MODE));
        steps.add(() -> sleep(240));
        steps.add(() -> showPage("training"));
        for (String sub : new String[]{"schedule", "plans", "records", "library"}) {
            steps.add(() -> showSubPage(sub));
            steps.add(() -> sleep(240));
            steps.add(() -> capture("zh", "day", "1440x900", "training-" + sub, false));
        }
        steps.add(() -> showPage("coach"));
        for (String sub : new String[]{"overview", "report", "deep", "ai"}) {
            steps.add(() -> showSubPage(sub));
            steps.add(() -> {
                if ("report".equals(sub) || "overview".equals(sub)) {
                    sleep(1600);
                } else {
                    sleep(300);
                }
            });
            steps.add(() -> capture("zh", "day", "1440x900", "coach-" + sub, false));
        }

        steps.add(() -> showPage("progress"));
        for (String sub : new String[]{"overview", "body", "strength", "photos"}) {
            steps.add(() -> showSubPage(sub));
            steps.add(() -> sleep(240));
            steps.add(() -> capture("zh", "day", "1440x900", "progress-" + sub, false));
        }

        // 专注训练工作区（对话框内容放入独立舞台）
        steps.add(() -> captureFocus(plan));
        steps.add(() -> sleep(240));

        // 设置弹窗（深浅两套）
        for (String[] theme : new String[][]{{"day", "DAY_MODE"}, {"night", "NIGHT_MODE"}}) {
            steps.add(() -> styles.setCurrentStyle(UIStyleManager.UIStyle.valueOf(theme[1])));
            steps.add(() -> sleep(240));
            steps.add(() -> openSettings(theme[0]));
        }

        steps.add(stage::close);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 合成数据：训练会话、身体数据、饮食、日程，保证每个页面有内容可看。 */
    private static void seed(TrainingPlan plan) {
        LocalDate today = LocalDate.now();
        List<Exercise> exercises = plan.getExercises();
        if (exercises.isEmpty()) {
            return;
        }
        for (int day = 9; day >= 1; day -= 3) {
            TrainingSession session = new TrainingSession(today.minusDays(day));
            for (int i = 0; i < 3 && i < exercises.size(); i++) {
                TrainingSet first = new TrainingSet(60.0 + i * 10, 8);
                first.setState(TrainingSet.STATE_COMPLETED);
                TrainingSet second = new TrainingSet(62.5 + i * 10, 6);
                second.setState(TrainingSet.STATE_COMPLETED);
                session.addRecord(new TrainingRecord(exercises.get(i), List.of(first, second), 8.0, 0));
            }
            plan.addSession(session);
            try {
                new storage.TrainingSessionStorage().saveSession(plan, session);
            } catch (RuntimeException ignored) {
            }
        }
        for (int i = 5; i >= 0; i--) {
            BodyMeasurement measurement = new BodyMeasurement(today.minusDays(i * 3L));
            measurement.setWeight(72.6 - i * 0.2);
            measurement.setHeight(176.0);
            measurement.setBodyFatPercentage(17.5 + i * 0.1);
            measurement.setWaistCircumference(82.0 + i * 0.2);
            plan.getBodyDataManager().addMeasurement(measurement);
            try {
                new storage.BodyDataStorage().saveBodyData(measurement);
            } catch (RuntimeException ignored) {
            }
        }
        BodyMeasurement target = new BodyMeasurement(today.plusDays(60));
        target.setWeight(70.0);
        target.setBodyFatPercentage(15.0);
        plan.getBodyDataManager().setTargetMeasurement(target);
        try {
            DietStorage diet = new DietStorage();
            diet.addEntry(DietEntry.newEntry(today, "breakfast", "燕麦牛奶", 380, 18, 52, 9));
            diet.addEntry(DietEntry.newEntry(today, "lunch", "鸡胸肉米饭", 650, 45, 70, 15));
            diet.addEntry(DietEntry.newEntry(today.minusDays(1), "dinner", "牛肉面", 720, 38, 88, 20));
        } catch (RuntimeException ignored) {
        }
        try {
            List<PlannedWorkoutStore.PlannedExercise> planned = new ArrayList<>();
            for (int i = 0; i < 3 && i < exercises.size(); i++) {
                planned.add(new PlannedWorkoutStore.PlannedExercise(exercises.get(i).getName(), 3, 8, 8.0, 60 + i * 10));
            }
            PlannedWorkoutStore.save(plan.getName(), List.of(
                    new PlannedWorkoutStore.PlannedWorkout(today, "", "push", planned),
                    new PlannedWorkoutStore.PlannedWorkout(today.plusDays(2), "", "pull", planned)));
        } catch (RuntimeException ignored) {
        }
    }

    /** 优先走新壳层 API；旧版本用主 TabPane 兜底。 */
    private static void showPage(String page) {
        try {
            Method method = view.getClass().getMethod("showPage", String.class);
            method.invoke(view, page);
            return;
        } catch (NoSuchMethodException ignored) {
            // 旧版本兜底
        } catch (Exception failure) {
            throw new IllegalStateException("showPage 调用失败: " + page, failure);
        }
        TabPane tabs = (TabPane) scene.getRoot().lookup(".main-tabs");
        if (tabs == null) {
            throw new IllegalStateException("找不到主标签页，也没有 showPage 方法");
        }
        int index = switch (page) {
            case "today" -> 0;
            case "training" -> 1;
            case "diet" -> 2;
            case "progress" -> 3;
            default -> 4;
        };
        tabs.getSelectionModel().select(index);
    }

    /** 子页面：优先新 API；旧版本用培训/教练子标签页兜底。 */
    private static void showSubPage(String sub) {
        try {
            Method method = view.getClass().getMethod("showSubPage", String.class);
            method.invoke(view, sub);
            return;
        } catch (NoSuchMethodException ignored) {
            // 旧版本兜底
        } catch (Exception failure) {
            throw new IllegalStateException("showSubPage 调用失败: " + sub, failure);
        }
        TabPane subTabs = (TabPane) scene.getRoot().lookup(
                "plan".equals(sub) || "records".equals(sub) ? ".training-sub-tabs" : ".analysis-sub-tabs");
        if (subTabs == null) {
            throw new IllegalStateException("找不到子标签页: " + sub);
        }
        int index = switch (sub) {
            case "plan", "overview" -> 0;
            case "records", "report" -> 1;
            case "deep" -> 2;
            default -> 3;
        };
        if (index < subTabs.getTabs().size()) {
            subTabs.getSelectionModel().select(index);
        }
    }

    /** 改窗口尺寸并强制重新布局，保证快照真的按目标分辨率输出。 */
    private static void resizeTo(double width, double height) {
        if (stage == null || stage.getScene() == null) {
            return;
        }
        stage.setWidth(width);
        stage.setHeight(height);
        javafx.scene.Parent root = stage.getScene().getRoot();
        root.resize(width, height);
        root.applyCss();
        root.layout();
        root.requestLayout();
        root.layout();
    }

    private static void capture(String lang, String theme, String size, String page, boolean strict) {
        current = lang + "/" + theme + "/" + size + "/" + page;
        String file = lang + "-" + theme + "-" + size + "-" + page + ".png";
        long start = System.currentTimeMillis();
        Parent root = scene.getRoot();
        // 证据固定拍“页面顶部”：避免上一轮小窗口/缩放残留的滚动位置影响判断
        for (javafx.scene.Node node : root.lookupAll(".scroll-pane")) {
            if (node instanceof javafx.scene.control.ScrollPane scrollPane) {
                scrollPane.setVvalue(0);
                scrollPane.setHvalue(0);
            }
        }
        root.applyCss();
        root.layout();
        WritableImage image = root.snapshot(null, null);
        BufferedImage buffered = toBuffered(image);
        String note = analyze(buffered, strict);
        save(buffered, out.resolve(file));
        long ms = System.currentTimeMillis() - start;
        rows.add(String.format(Locale.ROOT, "%s\t%s\t%s\t%s\t%s\t%s\t%dms",
                note.startsWith("OK") ? "OK" : note.startsWith("BLANK") ? "BLANK" : "WARN",
                lang, theme, size, page, note, ms));
        total++;
        if (!note.startsWith("OK")) {
            if (note.startsWith("BLANK")) {
                blank++;
            }
        }
    }

    private static void captureFocus(TrainingPlan plan) {
        current = "zh/day/focus-workout";
        try {
            Class<?> viewClass = Class.forName("ui.workout.FocusWorkoutView");
            Class<?> modelClass = Class.forName("application.workout.WorkoutSessionModel");
            Class<?> draftClass = Class.forName("ui.workout.DraftStore");
            Method fromPlan = modelClass.getMethod("fromPlan", TrainingPlan.class,
                    PlannedWorkoutStore.PlannedWorkout.class, LocalDate.class);
            java.util.Optional<PlannedWorkoutStore.PlannedWorkout> planned = PlannedWorkoutStore.onDate(plan.getName(), LocalDate.now());
            Object model = fromPlan.invoke(null, plan, planned.orElse(null), LocalDate.now());
            Object draft = java.lang.reflect.Proxy.newProxyInstance(draftClass.getClassLoader(),
                    new Class<?>[]{draftClass}, (proxy, method, args) ->
                            method.getReturnType() == java.util.Optional.class ? java.util.Optional.empty() : null);
            java.lang.reflect.Constructor<?> constructor = viewClass.getDeclaredConstructor(Scene.class,
                    TrainingPlan.class, ui.AlertSink.class, draftClass, modelClass, String.class, boolean.class);
            constructor.setAccessible(true);
            ui.AlertSink sink = (type, titleKey, messageKey, args) -> { };
            Object focusView = constructor.newInstance(scene, plan, sink, draft, model, "capture", false);
            Method build = viewClass.getDeclaredMethod("buildContent");
            build.setAccessible(true);
            Node content = (Node) build.invoke(focusView);
            Method refresh = viewClass.getDeclaredMethod("refreshAll");
            refresh.setAccessible(true);
            refresh.invoke(focusView);
            javafx.scene.control.DialogPane pane = new javafx.scene.control.DialogPane();
            pane.setContent(content);
            pane.setPrefSize(1120, 780);
            for (String styleClass : scene.getRoot().getStyleClass()) {
                if (styleClass.startsWith("theme-")) {
                    pane.getStyleClass().add(styleClass);
                }
            }
            Scene focusScene = new Scene(pane, 1120, 780);
            focusScene.getStylesheets().addAll(scene.getStylesheets());
            Stage focusStage = new Stage();
            focusStage.setScene(focusScene);
            focusStage.setWidth(1120);
            focusStage.setHeight(780);
            focusStage.show();
            pane.applyCss();
            pane.layout();
            WritableImage image = pane.snapshot(null, null);
            BufferedImage buffered = toBuffered(image);
            String note = analyze(buffered, false);
            save(buffered, out.resolve("zh-day-1120x780-focus-workout.png"));
            rows.add(String.format(Locale.ROOT, "%s\tzh\tday\t1120x780\tfocus-workout\t%s\t0ms",
                    note.startsWith("OK") ? "OK" : note.startsWith("BLANK") ? "BLANK" : "WARN", note));
            total++;
            if (note.startsWith("BLANK")) {
                blank++;
            }
            focusStage.close();
        } catch (Throwable failure) {
            failed++;
            rows.add("FAILED\tzh/day/focus-workout\t" + failure);
        }
    }

    private static void openSettings(String theme) {
        current = "zh/" + theme + "/settings";
        Platform.runLater(() -> Platform.runLater(() -> {
            for (Window window : Window.getWindows()) {
                if (window == stage || !window.isShowing() || !(window instanceof Stage extra)) {
                    continue;
                }
                try {
                    sleep(280);
                    Parent root = window.getScene().getRoot();
                    root.applyCss();
                    root.layout();
                    WritableImage image = root.snapshot(null, null);
                    BufferedImage buffered = toBuffered(image);
                    String note = analyze(buffered, false);
                    save(buffered, out.resolve("zh-" + theme + "-settings.png"));
                    rows.add(String.format(Locale.ROOT, "%s\tzh\t%s\tsettings\tsettings\t%s\t0ms",
                            note.startsWith("OK") ? "OK" : note.startsWith("BLANK") ? "BLANK" : "WARN",
                            theme, note));
                    total++;
                    if (note.startsWith("BLANK")) {
                        blank++;
                    }
                } catch (Throwable failure) {
                    failed++;
                    rows.add("FAILED\tsettings\t" + failure);
                }
                window.hide();
            }
        }));
        try {
            ui.SettingsDialog.show(scene);
        } catch (Throwable failure) {
            failed++;
            rows.add("FAILED\tsettings-open\t" + failure);
        }
    }

    private static BufferedImage toBuffered(WritableImage image) {
        int width = (int) image.getWidth();
        int height = (int) image.getHeight();
        BufferedImage buffered = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        PixelReader reader = image.getPixelReader();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                buffered.setRGB(x, y, reader.getArgb(x, y));
            }
        }
        return buffered;
    }

    /** 像素级检查：唯一颜色数 + 亮度均值/标准差，判定是否接近纯色（黑屏/空白）。 */
    private static String analyze(BufferedImage image, boolean strict) {
        Set<Integer> colors = new HashSet<>();
        long count = 0;
        double sum = 0;
        double sumSq = 0;
        for (int y = 0; y < image.getHeight(); y += 2) {
            for (int x = 0; x < image.getWidth(); x += 2) {
                int rgb = image.getRGB(x, y) & 0xFFFFFF;
                if (colors.size() < 8192) {
                    colors.add(rgb);
                }
                int r = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                double l = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0;
                sum += l;
                sumSq += l * l;
                count++;
            }
        }
        double mean = sum / count;
        double variance = Math.max(0, sumSq / count - mean * mean);
        double sd = Math.sqrt(variance);
        int minColors = strict ? 96 : 24;
        boolean ok = colors.size() >= minColors && sd >= 0.015 && mean > 0.02 && mean < 0.985;
        return (ok ? "OK" : "BLANK") + String.format(Locale.ROOT, "(colors=%d,mean=%.3f,sd=%.3f)", colors.size(), mean, sd);
    }

    private static void save(BufferedImage image, Path path) {
        try {
            ImageIO.write(image, "png", path.toFile());
        } catch (Exception failure) {
            failed++;
            rows.add("FAILED\t" + path + "\t" + failure);
        }
    }

    private static void finish() {
        try (PrintWriter writer = new PrintWriter(Files.newBufferedWriter(out.resolve("manifest.tsv"), StandardCharsets.UTF_8))) {
            writer.println("status\tlang\ttheme\tsize\tpage\tpixels\tcost");
            for (String row : rows) {
                writer.println(row);
            }
        } catch (Exception failure) {
            failure.printStackTrace();
        }
        String summary = "TOTAL=" + total + "\nBLANK=" + blank + "\nFAILED=" + failed + "\n";
        try {
            Files.writeString(out.resolve("summary.txt"), summary, StandardCharsets.UTF_8);
        } catch (Exception failure) {
            failure.printStackTrace();
        }
        System.out.print(summary);
        Platform.exit();
        System.exit(blank > 0 || failed > 0 ? 1 : 0);
    }
}
