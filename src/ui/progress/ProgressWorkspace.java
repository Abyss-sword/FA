package ui.progress;

import javafx.beans.property.SimpleStringProperty;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import model.BodyMeasurement;
import model.Exercise;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import service.PhotoTimelineService;
import ui.BodyDataView;
import ui.PageLayout;
import ui.components.EmptyState;
import ui.components.PageHeader;
import ui.shell.SegmentedControl;
import util.DateFormats;
import util.LanguageManager;
import util.Units;

import java.io.ByteArrayInputStream;
import java.text.MessageFormat;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 进展工作空间（3.2）：概览 / 身体 / 力量与肌群 / 照片 四个分区。
 *
 * <p>把 3.1 分散在「身体数据 + 更多菜单 + 趋势/照片弹窗」里的内容收进一个页面：
 * 概览给出目标进度与体重趋势；身体保留指标卡与测量历史；力量与肌群复用 e1RM 与
 * 肌群训练量口径；照片只展示本地加密缩略图，完整管理仍走原照片时间轴对话框。
 * 页头固定，分区内容各自滚动，避免大屏/小屏下页头被滚动裁切。
 */
public final class ProgressWorkspace {

    /** 宿主回调：记录/目标/对比/历史/图表/趋势/照片/导入/导出/去训练。 */
    public record Actions(Runnable addCurrent, Runnable setTarget, Runnable compare, Runnable viewHistory,
                          Runnable chart, Runnable trends, Runnable photos, Runnable load,
                          Runnable export, Runnable openTraining) {
    }

    private final LanguageManager language = LanguageManager.getInstance();
    private final TrainingPlan plan;
    private final Actions actions;
    private final BodyDataView bodyView;

    private final PageHeader header = new PageHeader("", null);
    private final SegmentedControl tabs;
    private final StackPane content = new StackPane();
    private final Map<String, Node> sections = new LinkedHashMap<>();
    private final MenuButton more = new MenuButton();
    private final Button btnAdd = new Button();
    private final Button btnTarget = new Button();
    private final MenuItem miCompare = new MenuItem();
    private final MenuItem miHistory = new MenuItem();
    private final MenuItem miChart = new MenuItem();
    private final MenuItem miTrends = new MenuItem();
    private final MenuItem miPhotos = new MenuItem();
    private final MenuItem miLoad = new MenuItem();
    private final MenuItem miExport = new MenuItem();

    public ProgressWorkspace(TrainingPlan plan, Actions actions) {
        this.plan = plan;
        this.actions = actions;
        this.bodyView = new BodyDataView(plan, new BodyDataView.Actions(
                actions.addCurrent(), actions.setTarget(), actions.compare(), actions.viewHistory(),
                actions.chart(), actions.trends(), actions.photos(), actions.load(), actions.export()));

        tabs = new SegmentedControl(
                new SegmentedControl.Item("overview", "progress3.tab.overview"),
                new SegmentedControl.Item("body", "progress3.tab.body"),
                new SegmentedControl.Item("strength", "progress3.tab.strength"),
                new SegmentedControl.Item("photos", "progress3.tab.photos"));
        tabs.setId("progress-tabs");
        tabs.setOnChange(this::showSection);
        tabs.setMaxWidth(Region.USE_PREF_SIZE);

        btnAdd.getStyleClass().addAll("modern-button", "button-primary");
        btnAdd.setOnAction(e -> actions.addCurrent().run());
        btnAdd.setId("progress-add");
        btnTarget.getStyleClass().addAll("modern-button", "button-secondary");
        btnTarget.setOnAction(e -> actions.setTarget().run());
        more.getStyleClass().addAll("modern-button", "button-quiet");
        miCompare.setOnAction(e -> actions.compare().run());
        miHistory.setOnAction(e -> actions.viewHistory().run());
        miChart.setOnAction(e -> actions.chart().run());
        miTrends.setOnAction(e -> actions.trends().run());
        miPhotos.setOnAction(e -> actions.photos().run());
        miLoad.setOnAction(e -> actions.load().run());
        miExport.setOnAction(e -> actions.export().run());
        more.getItems().addAll(miCompare, miHistory, miChart, miTrends, miPhotos, miLoad, miExport);

        header.setActions(btnAdd, btnTarget, more);
        content.setId("progress-content");
        content.setMaxHeight(Double.MAX_VALUE);
        VBox.setVgrow(content, Priority.ALWAYS);

        updateTexts();
        rebuildSections();
        showSection("overview");
    }

    /** 页面节点：页头与分区导航固定，内容区各自滚动。 */
    public Node getView() {
        VBox page = new VBox(14, header, tabs, content);
        page.getStyleClass().add("progress-workspace");
        page.setMaxWidth(PageLayout.WIDE_MAX_WIDTH);
        page.setMaxHeight(Double.MAX_VALUE);
        VBox.setVgrow(content, Priority.ALWAYS);
        return page;
    }

    /** 数据变化后重建四个分区（保留当前分区）。 */
    public void refresh() {
        bodyView.refresh();
        rebuildSections();
        showSection(tabs.selectedId() == null ? "overview" : tabs.selectedId());
    }

    /** 切换分区；供壳层与截图工具使用。 */
    public void showSection(String id) {
        Node target = sections.get(id);
        if (target == null) {
            return;
        }
        for (Node node : sections.values()) {
            boolean active = node == target;
            node.setVisible(active);
            node.setManaged(active);
        }
        target.toFront();
        if (!id.equals(tabs.selectedId())) {
            tabs.select(id);
        }
    }

    /** 当前分区 id。 */
    public String currentSection() {
        return tabs.selectedId() == null ? "overview" : tabs.selectedId();
    }

    /** 语言切换后刷新文案并重建。 */
    public void updateTexts() {
        header.setEyebrow(language.getString("progress3.eyebrow"));
        header.setTitle(language.getString("progress3.title"));
        btnAdd.setText(language.getString("button.add.current.data"));
        btnTarget.setText(language.getString("button.set.target.data"));
        more.setText(language.getString("button.more"));
        miCompare.setText(language.getString("button.compare.data"));
        miHistory.setText(language.getString("button.view.history"));
        miChart.setText(language.getString("button.body.data.chart"));
        miTrends.setText(language.getString("button.trend.view"));
        miPhotos.setText(language.getString("btn.photo.timeline"));
        miLoad.setText(language.getString("button.load.body.data"));
        miExport.setText(language.getString("button.export.body.data"));
        tabs.updateTexts();
        updateSubtitle();
    }

    private void updateSubtitle() {
        List<BodyMeasurement> all = bodyView.measurements();
        BodyMeasurement latest = null;
        for (int i = all.size() - 1; i >= 0; i--) {
            if (all.get(i).getWeight() != null) {
                latest = all.get(i);
                break;
            }
        }
        String weight = latest == null ? "—" : Units.formatWeight(latest.getWeight()) + " " + Units.weightUnit();
        header.setSubtitle(MessageFormat.format(language.getString("progress3.subtitle"),
                latest == null ? "—" : DateFormats.display(latest.getDate()), weight, weekSessions()));
    }

    private int weekSessions() {
        LocalDate monday = LocalDate.now().with(java.time.DayOfWeek.MONDAY);
        int count = 0;
        for (TrainingSession session : plan.getSessions()) {
            if (session != null && !session.isEmpty() && !session.getDate().isBefore(monday)
                    && !session.getDate().isAfter(monday.plusDays(6))) {
                count++;
            }
        }
        return count;
    }

    // ---------------- 分区构建 ----------------

    private void rebuildSections() {
        sections.clear();
        sections.put("overview", wrap(overviewSection()));
        sections.put("body", wrap(bodySection()));
        sections.put("strength", wrap(strengthSection()));
        sections.put("photos", wrap(photosSection()));
        content.getChildren().setAll(sections.values());
        for (Node node : sections.values()) {
            node.setVisible(false);
            node.setManaged(false);
        }
        updateSubtitle();
    }

    private ScrollPane wrap(Node section) {
        ScrollPane scroll = PageLayout.scrollWide(section);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        return scroll;
    }

    private Node overviewSection() {
        VBox page = new VBox(14);
        page.getStyleClass().add("progress-page");
        page.setMaxWidth(PageLayout.WIDE_MAX_WIDTH);

        FlowPane kpis = new FlowPane(12, 12);
        kpis.getChildren().addAll(kpiWeight(), kpiBodyFat(), kpiBmi(), kpiWeek());
        page.getChildren().add(kpis);
        page.getChildren().add(goalCard());
        page.getChildren().add(bodyView.createWeightTrendSection());
        if (bodyView.measurements().isEmpty()) {
            Button first = new Button(language.getString("button.add.current.data"));
            first.getStyleClass().addAll("modern-button", "button-primary");
            first.setOnAction(e -> actions.addCurrent().run());
            page.getChildren().add(new EmptyState(language.getString("body.empty.title"),
                    language.getString("body.empty.hint"), first));
        }
        return page;
    }

    private Node kpiWeight() {
        List<BodyMeasurement> all = bodyView.measurements();
        BodyMeasurement latest = all.isEmpty() ? null : all.get(all.size() - 1);
        BodyMeasurement target = plan.getBodyDataManager().getTargetMeasurement();
        String value = latest == null || latest.getWeight() == null ? "—"
                : Units.formatWeight(latest.getWeight());
        String hint = target == null || target.getWeight() == null || latest == null
                || latest.getWeight() == null ? language.getString("progress3.kpi.no.target")
                : MessageFormat.format(language.getString("progress3.kpi.target.gap"),
                        Units.formatWeight(Math.abs(latest.getWeight() - target.getWeight())) + " " + Units.weightUnit());
        return kpi(language.getString("body.data.metric.weight"), value, Units.weightUnit(), hint);
    }

    private Node kpiBodyFat() {
        BodyMeasurement latest = lastWith(m -> m.getBodyFatPercentage());
        String value = latest == null ? "—" : String.format(Locale.ROOT, "%.1f", latest.getBodyFatPercentage());
        String hint = latest == null ? language.getString("progress3.kpi.no.data")
                : DateFormats.display(latest.getDate());
        return kpi(language.getString("body.data.metric.bodyFat"), value, "%", hint);
    }

    private Node kpiBmi() {
        BodyMeasurement latest = lastWith(m -> m.calculateBMI());
        String value = latest == null ? "—" : String.format(Locale.ROOT, "%.1f", latest.calculateBMI());
        String hint = latest == null ? language.getString("progress3.kpi.no.data")
                : DateFormats.display(latest.getDate());
        return kpi(language.getString("body.data.metric.bmi"), value, "", hint);
    }

    private Node kpiWeek() {
        double volume = 0;
        LocalDate monday = LocalDate.now().with(java.time.DayOfWeek.MONDAY);
        for (TrainingSession session : plan.getSessions()) {
            if (session != null && !session.isEmpty() && !session.getDate().isBefore(monday)
                    && !session.getDate().isAfter(monday.plusDays(6))) {
                volume += session.getTotalVolume();
            }
        }
        String hint = MessageFormat.format(language.getString("progress3.kpi.week.hint"),
                Math.round(Units.volumeToDisplay(volume)));
        return kpi(language.getString("progress3.kpi.week"), String.valueOf(weekSessions()),
                language.getString("progress3.kpi.sessions"), hint);
    }

    private VBox kpi(String label, String value, String unit, String hint) {
        VBox card = new VBox(2);
        card.getStyleClass().add("v2-card");
        card.setPadding(new Insets(14, 16, 14, 16));
        card.setMinWidth(190);
        Label key = new Label(label);
        key.getStyleClass().add("v2-card-title");
        HBox valueRow = new HBox(6);
        valueRow.setAlignment(Pos.BASELINE_LEFT);
        Label number = new Label(value);
        number.getStyleClass().add("v2-number");
        valueRow.getChildren().add(number);
        if (unit != null && !unit.isBlank()) {
            Label suffix = new Label(unit);
            suffix.getStyleClass().add("v2-number-unit");
            valueRow.getChildren().add(suffix);
        }
        Label note = new Label(hint);
        note.getStyleClass().add("v2-muted");
        note.setWrapText(true);
        card.getChildren().addAll(key, valueRow, note);
        return card;
    }

    private Node goalCard() {
        BodyMeasurement target = plan.getBodyDataManager().getTargetMeasurement();
        BodyMeasurement latest = lastWith(m -> m.getWeight());
        VBox card = new VBox(8);
        card.getStyleClass().add("today-card");
        card.setPadding(new Insets(16));
        HBox head = new HBox(8);
        head.setAlignment(Pos.CENTER_LEFT);
        Label title = new Label(language.getString("progress3.goal.title"));
        title.getStyleClass().add("v2-card-title");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Label badge = new Label(target == null || target.getWeight() == null
                ? language.getString("progress3.goal.none")
                : MessageFormat.format(language.getString("progress3.goal.target"),
                Units.formatWeight(target.getWeight()) + " " + Units.weightUnit()));
        badge.getStyleClass().addAll("v2-pill", "v2-pill-accent");
        head.getChildren().addAll(title, spacer, badge);
        card.getChildren().add(head);

        if (target == null || target.getWeight() == null || latest == null || latest.getWeight() == null) {
            Label hint = new Label(language.getString("progress3.goal.hint"));
            hint.getStyleClass().add("v2-muted");
            hint.setWrapText(true);
            Button set = new Button(language.getString("button.set.target.data"));
            set.getStyleClass().addAll("modern-button", "button-secondary", "modern-button-sm");
            set.setOnAction(e -> actions.setTarget().run());
            card.getChildren().addAll(hint, set);
            return card;
        }

        Double firstWeight = null;
        for (BodyMeasurement measurement : bodyView.measurements()) {
            if (measurement.getWeight() != null) {
                firstWeight = measurement.getWeight();
                break;
            }
        }
        double start = firstWeight == null ? latest.getWeight() : firstWeight;
        double goal = target.getWeight();
        double current = latest.getWeight();
        double progress = progress(start, current, goal);
        ProgressBar bar = new ProgressBar(0);
        bar.getStyleClass().add("v2-bar");
        javafx.application.Platform.runLater(() -> ui.motion.Motion.progress(bar, progress));
        bar.setMaxWidth(Double.MAX_VALUE);
        Label caption = new Label(MessageFormat.format(language.getString("progress3.goal.progress"),
                Math.round(progress * 100), signed(current - goal) + " " + Units.weightUnit()));
        caption.getStyleClass().add("v2-muted");
        caption.setWrapText(true);
        card.getChildren().addAll(bar, caption);
        return card;
    }

    /** 目标进度：从首次记录到目标（支持增重/减重方向），超出目标按 100% 截断。 */
    private static double progress(double start, double current, double target) {
        double total = start - target;
        if (Math.abs(total) < 1e-9) {
            return Math.abs(current - target) < 1e-9 ? 1 : 0;
        }
        double done = start - current;
        return Math.max(0, Math.min(1, done / total));
    }

    private String signed(double value) {
        double rounded = Math.round(Units.weightToDisplay(value) * 10) / 10.0;
        if (Math.abs(rounded) < 0.05) {
            return "0";
        }
        return (rounded > 0 ? "+" : "−") + Math.abs(rounded);
    }

    private Node bodySection() {
        VBox page = new VBox(14);
        page.getStyleClass().add("progress-page");
        Node cards = bodyView.createMetricCards();
        if (cards != null) {
            page.getChildren().add(cards);
        } else {
            page.getChildren().add(new EmptyState(language.getString("body.empty.title"),
                    language.getString("body.empty.hint")));
        }
        page.getChildren().add(measurementHistory());
        return page;
    }

    private Node measurementHistory() {
        TableView<BodyMeasurement> table = new TableView<>();
        table.getStyleClass().add("table-view");
        table.setId("progress-history");
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        table.setFixedCellSize(36);

        TableColumn<BodyMeasurement, String> date = new TableColumn<>(language.getString("progress3.history.date"));
        date.setCellValueFactory(cell -> new SimpleStringProperty(DateFormats.display(cell.getValue().getDate())));
        date.setPrefWidth(120);
        TableColumn<BodyMeasurement, String> weight = new TableColumn<>(language.getString("progress3.history.weight"));
        weight.setCellValueFactory(cell -> new SimpleStringProperty(cell.getValue().getWeight() == null ? "—"
                : Units.formatWeight(cell.getValue().getWeight()) + " " + Units.weightUnit()));
        TableColumn<BodyMeasurement, String> fat = new TableColumn<>(language.getString("progress3.history.bodyfat"));
        fat.setCellValueFactory(cell -> new SimpleStringProperty(cell.getValue().getBodyFatPercentage() == null ? "—"
                : String.format(Locale.ROOT, "%.1f%%", cell.getValue().getBodyFatPercentage())));
        TableColumn<BodyMeasurement, String> bmi = new TableColumn<>(language.getString("progress3.history.bmi"));
        bmi.setCellValueFactory(cell -> new SimpleStringProperty(cell.getValue().calculateBMI() == null ? "—"
                : String.format(Locale.ROOT, "%.1f", cell.getValue().calculateBMI())));
        TableColumn<BodyMeasurement, String> waist = new TableColumn<>(language.getString("progress3.history.waist"));
        waist.setCellValueFactory(cell -> new SimpleStringProperty(cell.getValue().getWaistCircumference() == null ? "—"
                : Units.formatLength(cell.getValue().getWaistCircumference())));
        table.getColumns().addAll(date, weight, fat, bmi, waist);

        List<BodyMeasurement> items = new ArrayList<>(bodyView.measurements());
        items.sort(Comparator.comparing(BodyMeasurement::getDate).reversed());
        table.getItems().setAll(items);
        table.setPrefHeight(Math.max(3, Math.min(10, items.size())) * 36.0 + 46);
        table.setMinHeight(Region.USE_PREF_SIZE);
        table.setMaxHeight(Region.USE_PREF_SIZE);
        VBox card = new VBox(8);
        card.getStyleClass().add("today-card");
        card.setPadding(new Insets(16));
        Label title = new Label(language.getString("progress3.history.title"));
        title.getStyleClass().add("v2-card-title");
        card.getChildren().addAll(title, table);
        return card;
    }

    // ---------------- 力量与肌群 ----------------

    private record StrengthRow(String exercise, String group, double bestE1rm, double bestWeight,
                               int bestReps, double volume, LocalDate last) {
    }

    private Node strengthSection() {
        VBox page = new VBox(14);
        page.getStyleClass().add("progress-page");
        List<StrengthRow> rows = strengthRows();
        if (rows.isEmpty()) {
            Button train = new Button(language.getString("progress3.strength.go.train"));
            train.getStyleClass().addAll("modern-button", "button-primary");
            train.setOnAction(e -> actions.openTraining().run());
            page.getChildren().add(new EmptyState(language.getString("progress3.strength.empty.title"),
                    language.getString("progress3.strength.empty.hint"), train));
        } else {
            page.getChildren().add(strengthTable(rows));
        }
        page.getChildren().add(muscleBalanceCard());
        return page;
    }

    private List<StrengthRow> strengthRows() {
        Map<String, double[]> best = new LinkedHashMap<>();
        Map<String, LocalDate> last = new LinkedHashMap<>();
        Map<String, String> groups = new LinkedHashMap<>();
        Map<String, Double> volume28 = new LinkedHashMap<>();
        LocalDate cutoff = LocalDate.now().minusDays(28);
        java.util.Set<String> flags = new java.util.HashSet<>();
        for (TrainingSession session : plan.getSessions()) {
            if (session == null || session.isEmpty() || session.getDate() == null) {
                continue;
            }
            for (TrainingRecord record : session.getRecords()) {
                Exercise exercise = record.getExercise();
                if (exercise == null || exercise.getName() == null) {
                    continue;
                }
                String name = exercise.getName();
                groups.put(name, exercise.getMuscleGroup() == null ? "" : exercise.getMuscleGroup().getDescription());
                for (TrainingSet set : record.getSets()) {
                    if (set == null || set.isWarmup() || set.isFailed()) {
                        continue;
                    }
                    String state = set.getState();
                    if (state != null && !TrainingSet.STATE_COMPLETED.equals(state)) {
                        continue;
                    }
                    double weightKg = set.getWeight();
                    int reps = set.getReps();
                    if (weightKg <= 0 || reps <= 0) {
                        continue;
                    }
                    double volume = weightKg * reps;
                    if (!session.getDate().isBefore(cutoff)) {
                        volume28.merge(name, volume, Double::sum);
                    }
                    Double e1rm = intelligence.E1rmCalculator.estimate(weightKg, reps, true, false,
                            set.getRir(), set.getRpe(), false, flags);
                    double[] current = best.computeIfAbsent(name, key -> new double[]{0, 0, 0});
                    if (e1rm != null && e1rm > current[0]) {
                        current[0] = e1rm;
                    }
                    if (weightKg > current[1] || (weightKg == current[1] && reps > current[2])) {
                        current[1] = weightKg;
                        current[2] = reps;
                    }
                    LocalDate date = session.getDate();
                    last.merge(name, date, (a, b) -> a.isAfter(b) ? a : b);
                }
            }
        }
        List<StrengthRow> rows = new ArrayList<>();
        for (Map.Entry<String, double[]> entry : best.entrySet()) {
            double[] values = entry.getValue();
            if (values[0] <= 0 && values[1] <= 0) {
                continue;
            }
            rows.add(new StrengthRow(entry.getKey(), groups.getOrDefault(entry.getKey(), ""),
                    values[0], values[1], (int) values[2],
                    volume28.getOrDefault(entry.getKey(), 0.0), last.get(entry.getKey())));
        }
        rows.sort(Comparator.comparingDouble(StrengthRow::bestE1rm).reversed());
        return rows.size() > 12 ? new ArrayList<>(rows.subList(0, 12)) : rows;
    }

    private Node strengthTable(List<StrengthRow> rows) {
        TableView<StrengthRow> table = new TableView<>();
        table.getStyleClass().add("table-view");
        table.setId("progress-strength");
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        table.setFixedCellSize(36);
        TableColumn<StrengthRow, String> name = new TableColumn<>(language.getString("progress3.strength.exercise"));
        name.setCellValueFactory(cell -> new SimpleStringProperty(cell.getValue().exercise()));
        name.setPrefWidth(220);
        TableColumn<StrengthRow, String> group = new TableColumn<>(language.getString("progress3.strength.group"));
        group.setCellValueFactory(cell -> new SimpleStringProperty(cell.getValue().group()));
        group.setPrefWidth(90);
        TableColumn<StrengthRow, String> e1rm = new TableColumn<>(language.getString("progress3.strength.e1rm"));
        e1rm.setCellValueFactory(cell -> new SimpleStringProperty(cell.getValue().bestE1rm() <= 0 ? "—"
                : Units.formatWeight(cell.getValue().bestE1rm()) + " " + Units.weightUnit()));
        TableColumn<StrengthRow, String> bestSet = new TableColumn<>(language.getString("progress3.strength.best"));
        bestSet.setCellValueFactory(cell -> new SimpleStringProperty(cell.getValue().bestWeight() <= 0 ? "—"
                : Units.formatWeight(cell.getValue().bestWeight()) + "kg × " + cell.getValue().bestReps()));
        TableColumn<StrengthRow, String> volume = new TableColumn<>(language.getString("progress3.strength.volume"));
        volume.setCellValueFactory(cell -> new SimpleStringProperty(Units.formatVolume(cell.getValue().volume())));
        TableColumn<StrengthRow, String> date = new TableColumn<>(language.getString("progress3.strength.last"));
        date.setCellValueFactory(cell -> new SimpleStringProperty(cell.getValue().last() == null ? "—"
                : DateFormats.display(cell.getValue().last())));
        table.getColumns().addAll(name, group, e1rm, bestSet, volume, date);
        table.getItems().setAll(rows);
        table.setPrefHeight(Math.max(3, Math.min(10, rows.size())) * 36.0 + 46);
        table.setMinHeight(Region.USE_PREF_SIZE);
        table.setMaxHeight(Region.USE_PREF_SIZE);

        VBox card = new VBox(8);
        card.getStyleClass().add("today-card");
        card.setPadding(new Insets(16));
        Label title = new Label(language.getString("progress3.strength.title"));
        title.getStyleClass().add("v2-card-title");
        Label note = new Label(language.getString("progress3.strength.note"));
        note.getStyleClass().add("v2-muted");
        note.setWrapText(true);
        card.getChildren().addAll(title, note, table);
        return card;
    }

    private Node muscleBalanceCard() {
        Map<MuscleGroup, Double> volume = new LinkedHashMap<>();
        LocalDate cutoff = LocalDate.now().minusDays(28);
        for (TrainingSession session : plan.getSessions()) {
            if (session == null || session.isEmpty() || session.getDate() == null
                    || session.getDate().isBefore(cutoff)) {
                continue;
            }
            for (TrainingRecord record : session.getRecords()) {
                Exercise exercise = record.getExercise();
                if (exercise == null || exercise.getMuscleGroup() == null) {
                    continue;
                }
                for (TrainingSet set : record.getSets()) {
                    if (set == null || set.isWarmup() || set.isFailed() || set.getWeight() <= 0) {
                        continue;
                    }
                    volume.merge(exercise.getMuscleGroup(), set.getWeight() * set.getReps(), Double::sum);
                }
            }
        }
        VBox card = new VBox(8);
        card.getStyleClass().add("today-card");
        card.setPadding(new Insets(16));
        Label title = new Label(language.getString("progress3.muscle.title"));
        title.getStyleClass().add("v2-card-title");
        card.getChildren().add(title);
        if (volume.isEmpty()) {
            Label hint = new Label(language.getString("progress3.muscle.empty"));
            hint.getStyleClass().add("v2-muted");
            hint.setWrapText(true);
            card.getChildren().add(hint);
        } else {
            Node chart = new ui.chart.MuscleBalanceBarChart().createChart(volume);
            if (chart instanceof javafx.scene.chart.BarChart<?, ?> barChart) {
                barChart.setTitle("");
                barChart.setPrefHeight(300);
                barChart.setMaxHeight(340);
                barChart.setAnimated(false);
            }
            card.getChildren().add(chart);
            Label note = new Label(language.getString("progress3.muscle.note"));
            note.getStyleClass().add("v2-muted");
            note.setWrapText(true);
            card.getChildren().add(note);
        }
        return card;
    }

    // ---------------- 照片 ----------------

    private Node photosSection() {
        VBox page = new VBox(14);
        page.getStyleClass().add("progress-page");
        HBox actionsRow = new HBox(8);
        Button manage = new Button(language.getString("progress3.photos.manage"));
        manage.getStyleClass().addAll("modern-button", "button-secondary");
        manage.setOnAction(e -> actions.photos().run());
        Button refresh = new Button(language.getString("progress3.photos.refresh"));
        refresh.getStyleClass().addAll("modern-button", "button-quiet");
        refresh.setOnAction(e -> refresh());
        actionsRow.getChildren().addAll(manage, refresh);
        page.getChildren().add(actionsRow);

        Label note = new Label(language.getString("progress3.photos.note"));
        note.getStyleClass().add("v2-muted");
        note.setWrapText(true);
        page.getChildren().add(note);

        FlowPane grid = new FlowPane(12, 12);
        grid.getStyleClass().add("photo-grid");
        List<model.ProgressPhoto> photos;
        try {
            photos = PhotoTimelineService.listAll();
        } catch (RuntimeException ex) {
            photos = List.of();
            Label failed = new Label(language.getString("progress3.photos.failed"));
            failed.getStyleClass().add("v2-muted");
            failed.setWrapText(true);
            page.getChildren().add(failed);
        }
        for (model.ProgressPhoto photo : photos) {
            grid.getChildren().add(photoCard(photo));
        }
        if (photos.isEmpty()) {
            page.getChildren().add(new EmptyState(language.getString("progress3.photos.empty.title"),
                    language.getString("progress3.photos.empty.hint")));
        } else {
            page.getChildren().add(grid);
        }
        return page;
    }

    private Node photoCard(model.ProgressPhoto photo) {
        VBox card = new VBox(4);
        card.getStyleClass().add("photo-card");
        card.setAlignment(Pos.TOP_LEFT);
        Node thumb;
        try {
            byte[] bytes = PhotoTimelineService.loadThumbnailBytes(photo.uuid());
            ImageView view = new ImageView(new Image(new ByteArrayInputStream(bytes), 120, 120, true, true));
            thumb = view;
        } catch (RuntimeException ex) {
            Label unavailable = new Label(language.getString("photo.thumbnail.unavailable"));
            unavailable.getStyleClass().add("v2-faint");
            thumb = unavailable;
        }
        Label date = new Label(DateFormats.display(photo.date()));
        date.getStyleClass().add("v2-h3");
        String viewKey = "photo.view." + photo.view().name().toLowerCase(Locale.ROOT);
        String viewText = language.getString(viewKey);
        if (viewText.equals(viewKey)) {
            viewText = photo.view().name();
        }
        Label meta = new Label(viewText + (photo.note() == null || photo.note().isBlank() ? "" : "  ·  " + photo.note()));
        meta.getStyleClass().add("v2-faint");
        meta.setWrapText(true);
        meta.setMaxWidth(150);
        card.getChildren().addAll(thumb, date, meta);
        card.setOnMouseClicked(e -> actions.photos().run());
        return card;
    }

    private BodyMeasurement lastWith(java.util.function.Function<BodyMeasurement, Double> getter) {
        List<BodyMeasurement> all = bodyView.measurements();
        for (int i = all.size() - 1; i >= 0; i--) {
            if (getter.apply(all.get(i)) != null) {
                return all.get(i);
            }
        }
        return null;
    }
}
