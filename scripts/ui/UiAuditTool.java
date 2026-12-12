import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Labeled;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.Background;
import javafx.scene.layout.BackgroundFill;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Paint;
import javafx.scene.paint.Stop;
import javafx.scene.text.Text;
import javafx.stage.Stage;
import javafx.stage.Window;
import ui.MainView;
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
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;

/**
 * 界面体检工具：在真实 JavaFX 工具包里用合成数据构造主界面，逐个语言 × 主题 × 页面（含常用弹窗）检查
 * 两件看图才能发现的事——文字被截断成省略号、文字与背景对比度不足——并顺手存一张快照。
 *
 * <p>不进入生产构建；用 scripts/ui/Run-UiAudit.ps1 编译运行，数据目录隔离在 target 下。
 * 输出 report.tsv（TRUNC / CONTRAST 两类行）与 summary.txt，供改动前后对比。
 */
public class UiAuditTool {

    private static final double WARN_RATIO = 4.5;
    private static final Set<String> lines = new LinkedHashSet<>();
    private static int truncCount;
    private static int contrastCount;
    private static int labeledCount;
    private static Path outDir;
    private static final List<Runnable> steps = new ArrayList<>();
    private static final List<String> notes = new ArrayList<>();
    private static volatile String currentStep = "startup";
    private static Stage mainStage;

    public static void main(String[] args) throws Exception {
        outDir = Path.of(args[0]);
        Files.createDirectories(outDir);
        CountDownLatch latch = new CountDownLatch(1);
        Platform.startup(latch::countDown);
        Platform.setImplicitExit(false);
        latch.await();
        // 看门狗：某个弹窗没能自动关闭时不要无限挂住，报出卡在哪一步
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(8 * 60 * 1000L);
            } catch (InterruptedException interrupted) {
                return;
            }
            System.out.println("AUDIT_TIMEOUT at " + currentStep);
            System.exit(3);
        }, "ui-audit-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
        Platform.runLater(() -> {
            try {
                plan();
                runStep(0);
            } catch (Throwable failure) {
                failure.printStackTrace();
                System.exit(2);
            }
        });
    }

    private static void runStep(int index) {
        if (index >= steps.size()) {
            finish();
            return;
        }
        try {
            steps.get(index).run();
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(2);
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
        MainView view = new MainView(plan, scoring, progress, fatigue, suggestion, risk);
        Scene scene = new Scene(view, 1440, 900);
        Stage stage = new Stage();
        stage.setScene(scene);
        stage.setWidth(1440);
        stage.setHeight(900);
        stage.show();
        mainStage = stage;
        UIStyleManager styles = UIStyleManager.getInstance();
        styles.setMainScene(scene);
        // 等后台启动加载落地（它会重建今日/进展页），再开始体检
        steps.add(() -> {
            try {
                Thread.sleep(1500);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        steps.add(() -> { });
        steps.add(() -> notes.add("SEED sessions=" + plan.getSessions().size() + " body="
                + plan.getBodyDataManager().getAllMeasurements().size() + " target="
                + (plan.getBodyDataManager().getTargetMeasurement() != null)));

        for (LanguageManager.Language lang : LanguageManager.Language.values()) {
            for (UIStyleManager.UIStyle style : UIStyleManager.UIStyle.values()) {
                steps.add(() -> {
                    LanguageManager.getInstance().setCurrentLanguage(lang);
                    styles.setCurrentStyle(style);
                    UiScale.applyWithScale(scene, 100);
                });
                MainView shellView = view;
                for (int tab = 0; tab < 5; tab++) {
                    final int tabIndex = tab;
                    int subCount = tab == 1 ? 2 : tab == 4 ? 4 : 1;
                    for (int sub = 0; sub < subCount; sub++) {
                        final int subIndex = sub;
                        steps.add(() -> {
                            ui.shell.AppPage page = switch (tabIndex) {
                                case 0 -> ui.shell.AppPage.TODAY;
                                case 1 -> ui.shell.AppPage.TRAINING;
                                case 2 -> ui.shell.AppPage.DIET;
                                case 3 -> ui.shell.AppPage.PROGRESS;
                                default -> ui.shell.AppPage.COACH;
                            };
                            shellView.showPage(page);
                            if (tabIndex == 1) {
                                shellView.showSubPage(subIndex == 0 ? "plan" : "records");
                            } else if (tabIndex == 4) {
                                shellView.showSubPage(switch (subIndex) {
                                    case 0 -> "overview";
                                    case 1 -> "report";
                                    case 2 -> "deep";
                                    default -> "agent";
                                });
                            }
                        });
                        // 留一拍给布局与 runLater 回调，再体检
                        steps.add(() -> { });
                        steps.add(() -> {
                            currentStep = lang + "/" + style + "/tab" + tabIndex + "-" + subIndex;
                            audit(scene, lang.name().toLowerCase(Locale.ROOT),
                                    style.name().toLowerCase(Locale.ROOT), "tab" + tabIndex + "-" + subIndex, true);
                        });
                    }
                }
                steps.add(() -> {
                    try {
                        Scene focus = focusScene(plan, scene);
                        Stage focusStage = new Stage();
                        focusStage.setScene(focus);
                        focusStage.show();
                        audit(focus, lang.name().toLowerCase(Locale.ROOT),
                                style.name().toLowerCase(Locale.ROOT), "focus-workout", true);
                        focusStage.close();
                    } catch (Exception failure) {
                        throw new IllegalStateException(failure);
                    }
                });
                planDialogs(plan, scene, lang.name().toLowerCase(Locale.ROOT),
                        style.name().toLowerCase(Locale.ROOT));
            }
        }
        steps.add(stage::close);
    }

    private static TabPane firstTabPane(Parent parent) {
        for (Node child : parent.getChildrenUnmodifiable()) {
            if (child instanceof TabPane pane) {
                return pane;
            }
            if (child instanceof Parent inner) {
                TabPane found = firstTabPane(inner);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** 合成数据：让五个页面都有内容可检查。 */
    private static void seed(TrainingPlan plan) {
        LocalDate today = LocalDate.now();
        List<Exercise> exercises = plan.getExercises();
        for (int day = 9; day >= 1; day -= 3) {
            TrainingSession session = new TrainingSession(today.minusDays(day));
            for (int i = 0; i < 3 && i < exercises.size(); i++) {
                session.addRecord(new TrainingRecord(exercises.get(i),
                        List.of(new TrainingSet(60.0 + i * 10, 8), new TrainingSet(62.5 + i * 10, 6)), 8.0, 0));
            }
            plan.addSession(session);
            try {
                // 主界面启动时会从数据库重新加载，只放进内存的数据会被清掉
                new storage.TrainingSessionStorage().saveSession(plan, session);
            } catch (RuntimeException failure) {
                System.out.println("SEED_WARN session " + failure.getMessage());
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
            } catch (RuntimeException failure) {
                System.out.println("SEED_WARN body " + failure.getMessage());
            }
        }
        BodyMeasurement target = new BodyMeasurement(today.plusDays(60));
        target.setWeight(70.0);
        target.setBodyFatPercentage(15.0);
        plan.getBodyDataManager().setTargetMeasurement(target);
        try {
            DietStorage diet = new DietStorage();
            diet.addEntry(DietEntry.newEntry(today, "lunch", "鸡胸肉米饭", 650, 45, 70, 15));
            diet.addEntry(DietEntry.newEntry(today, "breakfast", "燕麦牛奶", 380, 18, 52, 9));
            diet.addEntry(DietEntry.newEntry(today.minusDays(1), "dinner", "牛肉面", 720, 38, 88, 20));
        } catch (RuntimeException failure) {
            System.out.println("SEED_WARN diet " + failure.getMessage());
        }
        try {
            List<PlannedWorkoutStore.PlannedExercise> planned = new ArrayList<>();
            for (int i = 0; i < 3 && i < exercises.size(); i++) {
                planned.add(new PlannedWorkoutStore.PlannedExercise(exercises.get(i).getName(), 3, 8, 8.0, 60 + i * 10));
            }
            PlannedWorkoutStore.save(plan.getName(), List.of(
                    new PlannedWorkoutStore.PlannedWorkout(today, "", "push", planned),
                    new PlannedWorkoutStore.PlannedWorkout(today.plusDays(2), "", "pull", planned)));
        } catch (RuntimeException failure) {
            System.out.println("SEED_WARN schedule " + failure.getMessage());
        }
    }

    /** 专注训练工作区是模态对话框，这里只取它的内容节点放进同主题的 DialogPane 里检查。 */
    private static Scene focusScene(TrainingPlan plan, Scene owner) throws Exception {
        Class<?> viewClass = Class.forName("ui.workout.FocusWorkoutView");
        Class<?> modelClass = Class.forName("application.workout.WorkoutSessionModel");
        Class<?> draftClass = Class.forName("ui.workout.DraftStore");
        application.workout.WorkoutLaunchContext context =
                application.workout.WorkoutLaunchContext.free(plan.getName(), LocalDate.now());
        Method fromContext = modelClass.getMethod("fromContext", TrainingPlan.class,
                application.workout.WorkoutLaunchContext.class);
        Object model = fromContext.invoke(null, plan, context);
        Object draft = java.lang.reflect.Proxy.newProxyInstance(draftClass.getClassLoader(),
                new Class<?>[] {draftClass}, (proxy, method, methodArgs) ->
                        method.getReturnType() == Optional.class ? Optional.empty() : null);
        Constructor<?> constructor = viewClass.getDeclaredConstructor(Scene.class, TrainingPlan.class,
                ui.AlertSink.class, draftClass, modelClass,
                application.workout.WorkoutLaunchContext.class, String.class, String.class, boolean.class);
        constructor.setAccessible(true);
        ui.AlertSink sink = (type, titleKey, messageKey, messageArgs) -> { };
        Object view = constructor.newInstance(owner, plan, sink, draft, model, context,
                context.draftKey(), null, false);
        Method build = viewClass.getDeclaredMethod("buildContent");
        build.setAccessible(true);
        Node content = (Node) build.invoke(view);
        Method refresh = viewClass.getDeclaredMethod("refreshAll");
        refresh.setAccessible(true);
        refresh.invoke(view);
        DialogPane pane = new DialogPane();
        pane.setContent(content);
        pane.setPrefSize(1120, 780);
        for (String styleClass : owner.getRoot().getStyleClass()) {
            if (styleClass.startsWith("theme-") || styleClass.equals("night-mode")) {
                pane.getStyleClass().add(styleClass);
            }
        }
        Scene scene = new Scene(pane, 1120, 780);
        scene.getStylesheets().addAll(owner.getStylesheets());
        return scene;
    }

    private static void audit(Scene scene, String lang, String theme, String page, boolean snapshot) {
        scene.getRoot().applyCss();
        scene.getRoot().layout();
        WritableImage image = scene.snapshot(null);
        if (snapshot) {
            save(image, outDir.resolve(lang + "-" + theme + "-" + page + ".png"));
        }
        walk(scene.getRoot(), lang, theme, page);
    }

    private static void walk(Node node, String lang, String theme, String page) {
        if (!node.isVisible()) {
            return;
        }
        if (node instanceof Labeled labeled) {
            check(labeled, lang, theme, page);
        } else if (node instanceof Text text && !(node.getParent() instanceof Labeled)) {
            checkText(text, lang, theme, page);
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                walk(child, lang, theme, page);
            }
        }
    }

    private static void check(Labeled labeled, String lang, String theme, String page) {
        String full = labeled.getText();
        if (full == null || full.isBlank() || labeled.getWidth() <= 0 || labeled.getHeight() <= 0) {
            return;
        }
        Text shownNode = null;
        for (Node child : labeled.getChildrenUnmodifiable()) {
            if (child instanceof Text text && child.isVisible()) {
                shownNode = text;
                break;
            }
        }
        if (shownNode == null) {
            return;
        }
        labeledCount++;
        String classes = String.join(".", labeled.getStyleClass());
        String expected = labeled.isMnemonicParsing() ? full.replace("_", "") : full;
        String shown = shownNode.getText() == null ? "" : shownNode.getText();
        String flatExpected = expected.replaceAll("\\s+", " ").trim();
        String flatShown = shown.replaceAll("\\s+", " ").trim();
        if (!flatShown.equals(flatExpected)) {
            String size = String.format(Locale.ROOT, "w=%.1f pref=%.1f min=%.1f", labeled.getWidth(),
                    labeled.prefWidth(-1), labeled.minWidth(-1));
            if (lines.add(String.join("\t", "TRUNC", lang, page, classes, clip(flatExpected), clip(flatShown), size))) {
                truncCount++;
            }
        }
        if (labeled.isDisabled()) {
            return;
        }
        Paint fill = shownNode.getFill();
        if (!(fill instanceof Color foreground)) {
            return;
        }
        Color background = backgroundOf(labeled);
        double opacity = effectiveOpacity(labeled) * foreground.getOpacity();
        Color blended = blend(foreground, background, opacity);
        double ratio = contrast(blended, background);
        if (ratio < WARN_RATIO) {
            if (lines.add(String.join("\t", "CONTRAST", lang + "/" + theme, page, classes,
                    String.format(Locale.ROOT, "%.2f", ratio), hex(blended), hex(background), clip(flatExpected)))) {
                contrastCount++;
            }
        }
    }

    /** 不属于 Labeled 的文字：输入框里的内容、图表坐标轴刻度等，只查对比度。 */
    private static void checkText(Text text, String lang, String theme, String page) {
        String content = text.getText();
        if (content == null || content.isBlank() || !(text.getFill() instanceof Color foreground)) {
            return;
        }
        String owner = "text";
        for (Node current = text.getParent(); current != null; current = current.getParent()) {
            if (current.isDisabled()) {
                return;
            }
            if (current instanceof TextInputControl input) {
                if (input.getText() == null || input.getText().isEmpty()) {
                    return; // 占位提示文字按设计就是弱化的
                }
                owner = "input." + String.join(".", input.getStyleClass());
                break;
            }
            if (!current.getStyleClass().isEmpty() && owner.equals("text")) {
                owner = "text<" + String.join(".", current.getStyleClass());
            }
        }
        labeledCount++;
        Color background = backgroundOf(text);
        Color blended = blend(foreground, background, effectiveOpacity(text) * foreground.getOpacity());
        double ratio = contrast(blended, background);
        if (ratio < WARN_RATIO) {
            String flat = content.replaceAll("\\s+", " ").trim();
            if (lines.add(String.join("\t", "CONTRAST", lang + "/" + theme, page, owner,
                    String.format(Locale.ROOT, "%.2f", ratio), hex(blended), hex(background), clip(flat)))) {
                contrastCount++;
            }
        }
    }

    // ---- 弹窗 ----

    private interface Opener {
        void open() throws Exception;
    }

    /** 逐个打开常用弹窗做同样的体检；模态弹窗在它自己的事件循环里被检查并关闭。 */
    private static void planDialogs(TrainingPlan plan, Scene owner, String lang, String theme) {
        ui.AlertSink sink = (type, titleKey, messageKey, messageArgs) -> { };
        LocalDate today = LocalDate.now();
        dialog("diet", lang, theme, () -> ui.DietDialog.show(owner, plan, sink));
        dialog("body-entry", lang, theme, () -> ui.BodyDataEntryDialog.show(owner, false, sink));
        dialog("body-history", lang, theme, () -> ui.BodyDataHistoryDialog.showHistory(owner, plan,
                new storage.BodyDataStorage(), sink, () -> { }));
        dialog("body-compare", lang, theme, () -> ui.BodyDataHistoryDialog.showComparison(owner, plan, sink));
        dialog("body-chart", lang, theme, () -> ui.BodyDataChartDialog.show(owner, plan,
                new ui.chart.BodyMetricAreaChart(), sink));
        dialog("backup", lang, theme, () -> ui.BackupDialog.show(owner, plan, () -> { }, sink));
        dialog("recycle", lang, theme, () -> ui.RecycleBinDialog.show(owner, plan, () -> { }, sink));
        dialog("settings", lang, theme, () -> ui.SettingsDialog.show(owner));
        dialog("calendar", lang, theme, () -> ui.TrainingCalendarDialog.show(owner, plan, sink));
        dialog("day-plan", lang, theme, () -> ui.DayPlanDialog.show(owner, plan, today));
        dialog("trend", lang, theme, () -> ui.TrendViewDialog.show(owner, plan, sink));
        dialog("cycle", lang, theme, () -> ui.planning.CyclePlanDialog.show(owner, plan, sink));
        dialog("photos", lang, theme, () -> ui.photo.PhotoTimelineDialog.show(owner, plan, sink));
        dialog("plan-generator", lang, theme, () -> ui.PlanGeneratorDialog.show(owner, plan, sink, week -> { }));
        dialog("session", lang, theme, () -> ui.TrainingSessionDialog.show(owner, plan, null, sink));
        dialog("exercises", lang, theme, () -> ui.ExerciseManagementDialog.show(owner, plan, sink, () -> null));
        dialog("exercise-picker", lang, theme, () -> ui.ExercisePickerDialog.showSingle(owner, plan, sink));
        dialog("schedule-edit", lang, theme, () -> ui.PlannedWorkoutEditDialog.show(owner, plan, today, sink));
        dialog("report-archive", lang, theme, () -> ui.ReportArchiveDialog.show(owner, plan.getName(), sink));
        dialog("profile", lang, theme, () -> ui.profile.FitnessProfileDialog.show(owner, () -> { }));
        dialog("confirm-danger", lang, theme, () -> ui.components.ConfirmDialog.showDanger(owner,
                LanguageManager.getInstance().getString("alert.title.confirm"),
                LanguageManager.getInstance().getString("focus.discard.message"),
                LanguageManager.getInstance().getString("focus.exit.discard"),
                LanguageManager.getInstance().getString("focus.exit.continue")));
    }

    private static void dialog(String name, String lang, String theme, Opener opener) {
        steps.add(() -> {
            currentStep = lang + "/" + theme + "/dialog-" + name;
            boolean[] seen = new boolean[1];
            // 两拍之后弹窗已完成首次布局；模态弹窗时这两拍跑在它的嵌套事件循环里
            Platform.runLater(() -> Platform.runLater(() -> closeExtraWindows(name, lang, theme, seen, 0)));
            try {
                opener.open();
            } catch (Throwable failure) {
                notes.add("DIALOG_ERROR " + currentStep + " " + failure);
            }
            if (!seen[0]) {
                // 非模态窗口：open() 立即返回，检查发生在后面的空步骤里
                return;
            }
        });
        steps.add(() -> { });
        steps.add(() -> { });
    }

    private static void closeExtraWindows(String name, String lang, String theme, boolean[] seen, int round) {
        List<Window> extra = new ArrayList<>();
        for (Window window : Window.getWindows()) {
            if (window != mainStage && window.isShowing() && window instanceof Stage) {
                extra.add(window);
            }
        }
        if (extra.isEmpty()) {
            if (round == 0 && !seen[0]) {
                notes.add("DIALOG_NOT_SHOWN " + lang + "/" + theme + "/" + name);
            }
            return;
        }
        // 最上层的先处理：弹窗里再弹出的提示框要先关
        for (int i = extra.size() - 1; i >= 0; i--) {
            Window window = extra.get(i);
            if (window.getScene() != null && round == 0) {
                seen[0] = true;
                try {
                    audit(window.getScene(), lang, theme, "dialog-" + name + (i == 0 ? "" : "-" + i),
                            "chinese".equals(lang));
                } catch (RuntimeException failure) {
                    notes.add("DIALOG_AUDIT_ERROR " + name + " " + failure);
                }
            }
            window.hide();
        }
        if (round < 3) {
            Platform.runLater(() -> closeExtraWindows(name, lang, theme, seen, round + 1));
        }
    }

    private static double effectiveOpacity(Node node) {
        double opacity = 1;
        for (Node current = node; current != null; current = current.getParent()) {
            opacity *= current.getOpacity();
        }
        return opacity;
    }

    private static Color backgroundOf(Node node) {
        for (Node current = node; current != null; current = current.getParent()) {
            if (current instanceof Region region) {
                Background background = region.getBackground();
                if (background == null) {
                    continue;
                }
                List<BackgroundFill> fills = background.getFills();
                for (int i = fills.size() - 1; i >= 0; i--) {
                    Color color = toColor(fills.get(i).getFill());
                    if (color != null && color.getOpacity() >= 0.6) {
                        return color;
                    }
                }
            }
        }
        return Color.WHITE;
    }

    private static Color toColor(Paint paint) {
        if (paint instanceof Color color) {
            return color;
        }
        if (paint instanceof LinearGradient gradient && !gradient.getStops().isEmpty()) {
            double r = 0, g = 0, b = 0, a = 0;
            for (Stop stop : gradient.getStops()) {
                r += stop.getColor().getRed();
                g += stop.getColor().getGreen();
                b += stop.getColor().getBlue();
                a += stop.getColor().getOpacity();
            }
            int n = gradient.getStops().size();
            return new Color(r / n, g / n, b / n, a / n);
        }
        return null;
    }

    private static Color blend(Color foreground, Color background, double alpha) {
        double a = Math.max(0, Math.min(1, alpha));
        return new Color(foreground.getRed() * a + background.getRed() * (1 - a),
                foreground.getGreen() * a + background.getGreen() * (1 - a),
                foreground.getBlue() * a + background.getBlue() * (1 - a), 1);
    }

    private static double contrast(Color a, Color b) {
        double la = luminance(a);
        double lb = luminance(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    private static double luminance(Color color) {
        return 0.2126 * channel(color.getRed()) + 0.7152 * channel(color.getGreen())
                + 0.0722 * channel(color.getBlue());
    }

    private static double channel(double value) {
        return value <= 0.03928 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
    }

    private static String hex(Color color) {
        return String.format(Locale.ROOT, "#%02x%02x%02x", (int) Math.round(color.getRed() * 255),
                (int) Math.round(color.getGreen() * 255), (int) Math.round(color.getBlue() * 255));
    }

    private static String clip(String text) {
        return text.length() > 60 ? text.substring(0, 60) + "~" : text;
    }

    private static void save(WritableImage image, Path path) {
        try {
            int width = (int) image.getWidth();
            int height = (int) image.getHeight();
            BufferedImage buffered = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            PixelReader reader = image.getPixelReader();
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    buffered.setRGB(x, y, reader.getArgb(x, y));
                }
            }
            ImageIO.write(buffered, "png", path.toFile());
        } catch (Exception failure) {
            System.out.println("SNAP_WARN " + path + " " + failure.getMessage());
        }
    }

    private static void finish() {
        try (PrintWriter writer = new PrintWriter(Files.newBufferedWriter(outDir.resolve("report.tsv"),
                StandardCharsets.UTF_8))) {
            for (String line : lines) {
                writer.println(line);
            }
        } catch (Exception failure) {
            failure.printStackTrace();
            System.exit(2);
        }
        StringBuilder noteText = new StringBuilder();
        for (String note : new LinkedHashSet<>(notes)) {
            noteText.append(note).append('\n');
        }
        String summary = "LABELED_CHECKED=" + labeledCount + "\nTRUNCATED=" + truncCount
                + "\nLOW_CONTRAST=" + contrastCount + "\n" + noteText;
        try {
            Files.writeString(outDir.resolve("summary.txt"), summary, StandardCharsets.UTF_8);
        } catch (Exception failure) {
            failure.printStackTrace();
        }
        System.out.print(summary);
        Platform.exit();
        System.exit(0);
    }
}
