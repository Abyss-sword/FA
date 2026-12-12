package ui.analysis;

import application.analysis.AnalysisExporter;
import application.analysis.AnalysisFilter;
import application.analysis.AnalysisPaging;
import application.analysis.AnalysisPoint;
import application.analysis.AnalysisResult;
import application.analysis.AnalysisSection;
import application.analysis.AnalysisSeries;
import application.analysis.AnalysisService;
import application.analysis.AnalysisView;
import application.analysis.AnalysisWindow;
import intelligence.DataCompleteness;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.chart.LineChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import model.MuscleGroup;
import model.TrainingPlan;
import ui.Toast;
import ui.anatomy.BodyMapData;
import ui.anatomy.BodyMapModel;
import ui.anatomy.BodyMapTexts;
import ui.anatomy.BodyMuscle;
import ui.anatomy.BodyMuscleMapView;
import ui.anatomy.LevelThresholds;
import ui.anatomy.MuscleState;
import util.LanguageManager;

import java.io.File;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * M3/AN-01 深度分析页：五视图统一时间窗/过滤查询，图表/表格/来源下钻/导出。
 *
 * <p>数据与缺失语义全部来自 application.analysis（Metric/来源契约）；本类只做展示，
 * 不自行推算趋势、不把缺失当 0。图表点为原始值，单位始终按存储口径（kg/cm/%/组）。
 */
public final class DeepAnalysisView {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final int PAGE_SIZE = 120;

    private final TrainingPlan plan;
    private final AnalysisService service = new AnalysisService();
    private final LanguageManager languageManager = LanguageManager.getInstance();
    private final BorderPane root = new BorderPane();
    private final VBox content = new VBox(12);
    private final Label statusLabel = new Label();
    private final Label warningsLabel = new Label();
    private final Label pageLabel = new Label();
    private ComboBox<AnalysisView> viewBox;
    private ComboBox<AnalysisWindow> windowBox;
    private ComboBox<MuscleGroup> muscleBox;
    private TextField exerciseField;
    private Label viewLabel;
    private Label windowLabel;
    private Button queryButton;
    private Button exportCsvButton;
    private Button exportMarkdownButton;
    private int offset;
    private AnalysisResult current;

    public DeepAnalysisView(TrainingPlan plan) {
        this.plan = plan;
        build();
    }

    public Node createView() {
        return root;
    }

    private void build() {
        buildToolbar();
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        root.setCenter(scroll);
        // 状态说明可以很长：允许换行并占满剩余宽度；页码不允许被压成省略号
        statusLabel.setWrapText(true);
        statusLabel.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        HBox.setHgrow(statusLabel, javafx.scene.layout.Priority.ALWAYS);
        statusLabel.setMaxWidth(Double.MAX_VALUE);
        pageLabel.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        HBox footer = new HBox(12, statusLabel, pageLabel);
        footer.setAlignment(Pos.CENTER_LEFT);
        footer.setPadding(new Insets(8));
        root.setBottom(footer);
        content.setPadding(new Insets(8));
        warningsLabel.setWrapText(true);
        warningsLabel.getStyleClass().add("label-warning");
        content.getChildren().add(warningsLabel);
        refresh();
    }

    /** 语言切换时重建工具栏文案并重渲染（宿主在语言变化后调用，保留当前选择）。 */
    public void updateTexts() {
        AnalysisView view = viewBox == null ? null : viewBox.getValue();
        AnalysisWindow window = windowBox == null ? null : windowBox.getValue();
        MuscleGroup muscle = muscleBox == null ? null : muscleBox.getValue();
        String exercise = exerciseField == null ? "" : exerciseField.getText();
        buildToolbar();
        if (view != null) {
            viewBox.setValue(view);
        }
        if (window != null) {
            windowBox.setValue(window);
        }
        muscleBox.setValue(muscle);
        exerciseField.setText(exercise);
        refresh();
    }

    /** 按当前语言重建工具栏控件（ComboBox 展示文案随语言切换需要新控件实例）。 */
    private void buildToolbar() {
        viewBox = new ComboBox<>();
        viewBox.getItems().addAll(AnalysisView.values());
        viewBox.setValue(AnalysisView.BODY);
        windowBox = new ComboBox<>();
        windowBox.getItems().addAll(AnalysisWindow.last7Days(), AnalysisWindow.last30Days(),
                AnalysisWindow.last90Days(), AnalysisWindow.all());
        windowBox.setValue(AnalysisWindow.last30Days());
        muscleBox = new ComboBox<>();
        muscleBox.getItems().add(null);
        muscleBox.getItems().addAll(MuscleGroup.values());
        exerciseField = new TextField();
        exerciseField.setPrefColumnCount(12);
        viewLabel = new Label();
        windowLabel = new Label();
        queryButton = new Button();
        exportCsvButton = new Button();
        exportMarkdownButton = new Button();
        queryButton.getStyleClass().addAll("modern-button", "button-primary");
        queryButton.setOnAction(event -> {
            offset = 0;
            refresh();
        });
        exportCsvButton.getStyleClass().add("modern-button");
        exportCsvButton.setOnAction(event -> export(true));
        exportMarkdownButton.getStyleClass().add("modern-button");
        exportMarkdownButton.setOnAction(event -> export(false));
        HBox toolbar = new HBox(8, viewLabel, viewBox, windowLabel, windowBox,
                muscleBox, exerciseField, queryButton, exportCsvButton, exportMarkdownButton);
        toolbar.setAlignment(Pos.CENTER_LEFT);
        toolbar.setPadding(new Insets(8));
        root.setTop(toolbar);
        applyTexts();
    }

    /** 更新工具栏/下拉框等静态文案（动态内容在 render 中按当前语言生成）。 */
    private void applyTexts() {
        viewLabel.setText(text("analysis.deep.label.view"));
        windowLabel.setText(text("analysis.deep.label.window"));
        queryButton.setText(text("analysis.deep.query"));
        exportCsvButton.setText(text("analysis.deep.export.csv"));
        exportMarkdownButton.setText(text("analysis.deep.export.markdown"));
        exerciseField.setPromptText(text("analysis.deep.exercise.prompt"));
        viewBox.setConverter(new javafx.util.StringConverter<>() {
            @Override public String toString(AnalysisView item) {
                return item == null ? "" : text(item.i18nKey());
            }
            @Override public AnalysisView fromString(String string) { return null; }
        });
        windowBox.setConverter(new javafx.util.StringConverter<>() {
            @Override public String toString(AnalysisWindow item) {
                return item == null ? "" : text(item.i18nKey());
            }
            @Override public AnalysisWindow fromString(String string) { return null; }
        });
        muscleBox.setConverter(new javafx.util.StringConverter<>() {
            @Override public String toString(MuscleGroup item) {
                return item == null ? text("analysis.deep.filter.muscle.all") : item.getDescription();
            }
            @Override public MuscleGroup fromString(String string) { return null; }
        });
    }

    /** 结果窗口的本地化文本（预设窗口 + 具体起止日期）。 */
    private String resolvedWindowText(AnalysisResult result) {
        AnalysisWindow.Resolved resolved = result.resolvedWindow();
        if (resolved.kind() == AnalysisWindow.Kind.ALL) {
            return format("analysis.deep.window.all.resolved", resolved.end());
        }
        String dates = format("analysis.deep.range", resolved.start(), resolved.end());
        return format("analysis.deep.window.resolved", text(resolved.kind().i18nKey()), dates);
    }

    /** 数据充分度的本地化文本。 */
    private String completenessText(AnalysisResult result) {
        return text("analysis.deep.completeness." + result.dataCompleteness().name());
    }

    /** 重新查询并渲染（窗口/过滤条件变化时调用）。 */
    public void refresh() {
        try {
            AnalysisFilter filter = AnalysisFilter.none();
            if (muscleBox.getValue() != null) {
                filter = AnalysisFilter.ofMuscle(muscleBox.getValue());
            } else if (exerciseField.getText() != null && !exerciseField.getText().isBlank()) {
                filter = AnalysisFilter.ofExercise(exerciseField.getText().trim());
            }
            current = service.query(plan, viewBox.getValue(), windowBox.getValue(), filter,
                    AnalysisPaging.of(offset, PAGE_SIZE));
            render();
        } catch (RuntimeException ex) {
            content.getChildren().clear();
            content.getChildren().add(new Label(format("analysis.deep.failed", messageOf(ex))));
        }
    }

    private void render() {
        content.getChildren().clear();
        if (current == null) {
            return;
        }
        warningsLabel.setText(current.warnings().isEmpty() ? ""
                : String.join(text("analysis.deep.warning.separator"), current.warnings()));
        content.getChildren().add(warningsLabel);
        if (current.dataCompleteness() == DataCompleteness.INSUFFICIENT) {
            Label gate = new Label(text("analysis.deep.gate.insufficient"));
            gate.setWrapText(true);
            gate.getStyleClass().add("label-warning");
            content.getChildren().add(gate);
        }
        statusLabel.setText(format("analysis.deep.status", resolvedWindowText(current),
                completenessText(current), current.algorithmVersion(), current.dataVersion()));
        pageLabel.setText(current.page().totalCount() == 0 ? ""
                : format("analysis.deep.page", current.page().offset() + 1,
                current.page().offset() + current.page().returnedCount(),
                current.page().totalCount()));

        if (current.isEmpty()) {
            Label empty = new Label(text("analysis.deep.empty"));
            empty.setWrapText(true);
            content.getChildren().add(empty);
        }
        if (current.view() == AnalysisView.MUSCLE_VOLUME) {
            content.getChildren().add(buildBodyMap());
        }
        int charts = 0;
        for (AnalysisSeries series : current.series()) {
            if (series.points().isEmpty()) {
                continue;
            }
            if (current.view() != AnalysisView.MUSCLE_VOLUME && charts < 6) {
                content.getChildren().add(buildChart(series));
                charts++;
            } else if (current.view() == AnalysisView.MUSCLE_VOLUME && charts < 2
                    && series.points().size() > 1) {
                content.getChildren().add(buildChart(series));
                charts++;
            }
        }
        for (AnalysisSection section : current.sections()) {
            if (!section.rows().isEmpty()) {
                content.getChildren().add(buildSectionTable(section));
            }
        }
        HBox pager = new HBox(8);
        if (offset > 0) {
            Button prev = new Button(text("analysis.deep.prev"));
            prev.setOnAction(event -> {
                offset = Math.max(0, offset - PAGE_SIZE);
                refresh();
            });
            pager.getChildren().add(prev);
        }
        if (current.page().hasMore()) {
            Button next = new Button(text("analysis.deep.next"));
            next.setOnAction(event -> {
                offset = offset + PAGE_SIZE;
                refresh();
            });
            pager.getChildren().add(next);
        }
        if (!pager.getChildren().isEmpty()) {
            content.getChildren().add(pager);
        }
    }

    private Node buildChart(AnalysisSeries series) {
        double minX = series.points().stream().mapToDouble(point ->
                point.date().toEpochDay()).min().orElse(0);
        double maxX = series.points().stream().mapToDouble(point ->
                point.date().toEpochDay()).max().orElse(minX + 1);
        NumberAxis x = new NumberAxis(minX, maxX + 1, Math.max(1, (maxX - minX) / 8));
        x.setTickLabelFormatter(new javafx.util.StringConverter<>() {
            @Override public String toString(Number value) {
                return LocalDate.ofEpochDay(value.longValue()).format(DATE);
            }
            @Override public Number fromString(String string) { return 0; }
        });
        NumberAxis y = new NumberAxis();
        y.setLabel(series.unit());
        LineChart<Number, Number> chart = new LineChart<>(x, y);
        // 标题只放指标名；口径说明往往很长，放在图下方并允许换行，否则会被截成省略号
        chart.setTitle(series.label());
        chart.setPrefHeight(240);
        chart.setCreateSymbols(true);
        chart.setLegendVisible(false);
        XYChart.Series<Number, Number> data = new XYChart.Series<>();
        for (AnalysisPoint point : series.points()) {
            XYChart.Data<Number, Number> item = new XYChart.Data<>(
                    point.date().toEpochDay(), point.value());
            item.setExtraValue(point);
            data.getData().add(item);
        }
        chart.getData().add(data);
        for (XYChart.Data<Number, Number> item : data.getData()) {
            if (item.getNode() == null) {
                continue;
            }
            AnalysisPoint point = (AnalysisPoint) item.getExtraValue();
            Tooltip.install(item.getNode(), new Tooltip(point.date() + "\n"
                    + series.label() + " = " + point.value() + " " + point.unit()
                    + "\n" + format("analysis.deep.tooltip.raw", point.rawValue())
                    + " · " + format("analysis.deep.tooltip.samples", point.sampleCount())
                    + "\n" + format("analysis.deep.tooltip.sources",
                    String.join(", ", point.sourceIds()))));
            item.getNode().setOnMouseClicked(event -> showSource(point));
        }
        VBox box = new VBox(4, chart);
        if (!series.note().isBlank()) {
            Label note = new Label(series.note());
            note.getStyleClass().add("label-info");
            note.setWrapText(true);
            note.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
            box.getChildren().add(note);
        }
        box.setPadding(new Insets(4));
        return box;
    }

    private Node buildSectionTable(AnalysisSection section) {
        TableView<AnalysisSection.Row> table = new TableView<>();
        TableColumn<AnalysisSection.Row, String> date = new TableColumn<>(
                text("analysis.deep.table.date"));
        date.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(
                cell.getValue().date() == null ? "" : cell.getValue().date().toString()));
        TableColumn<AnalysisSection.Row, String> label = new TableColumn<>(
                text("analysis.deep.table.item"));
        label.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(
                cell.getValue().label()));
        TableColumn<AnalysisSection.Row, String> value = new TableColumn<>(
                text("analysis.deep.table.value"));
        value.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(
                cell.getValue().value() + (cell.getValue().unit().isBlank() ? ""
                        : " " + cell.getValue().unit())));
        TableColumn<AnalysisSection.Row, String> source = new TableColumn<>(
                text("analysis.deep.table.source"));
        source.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(
                cell.getValue().sourceSummary()));
        table.getColumns().addAll(date, label, value, source);
        table.getItems().addAll(section.rows());
        table.setPrefHeight(Math.min(260, 40 + section.rows().size() * 26));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        Label title = new Label(section.label());
        title.getStyleClass().add("label-bold-13");
        VBox box = new VBox(4, title);
        if (!section.note().isBlank()) {
            Label note = new Label(section.note());
            note.setWrapText(true);
            note.getStyleClass().add("label-info");
            box.getChildren().add(note);
        }
        box.getChildren().add(table);
        return box;
    }

    private Node buildBodyMap() {
        Map<MuscleGroup, Double> direct = new EnumMap<>(MuscleGroup.class);
        Map<MuscleGroup, Double> indirect = new EnumMap<>(MuscleGroup.class);
        for (AnalysisSeries series : current.series()) {
            String id = series.id();
            if (!id.startsWith("muscle.")) {
                continue;
            }
            String[] parts = id.split("\\.", 3);
            if (parts.length < 3 || series.points().isEmpty()) {
                continue;
            }
            MuscleGroup group;
            try {
                group = MuscleGroup.valueOf(parts[1].toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException unknown) {
                continue;
            }
            double latest = series.points().get(series.points().size() - 1).value();
            if ("direct".equals(parts[2])) {
                direct.merge(group, latest, Double::sum);
            } else if ("indirect".equals(parts[2])) {
                indirect.merge(group, latest, Double::sum);
            }
        }
        // 分析结果只有肌群汇总，没有逐细分区域数据：把总量只放到该肌群的代表区域，
        // 避免把同一份大肌群总量复制给每个细分区域造成重复计数；其余区域保持灰色。
        Map<MuscleGroup, BodyMuscle> representatives = new EnumMap<>(MuscleGroup.class);
        for (BodyMuscle muscle : BodyMuscle.values()) {
            representatives.putIfAbsent(muscle.muscleGroup(), muscle);
        }
        List<MuscleState> states = new ArrayList<>();
        for (BodyMuscle muscle : BodyMuscle.values()) {
            int ds = 0;
            int is = 0;
            if (representatives.get(muscle.muscleGroup()) == muscle) {
                ds = (int) Math.round(direct.getOrDefault(muscle.muscleGroup(), 0.0));
                is = (int) Math.round(indirect.getOrDefault(muscle.muscleGroup(), 0.0));
            }
            if (ds + is == 0) {
                states.add(BodyMapData.emptyState(muscle, LevelThresholds.DEFAULT));
            } else {
                states.add(BodyMapData.state(muscle, ds + is, ds, is, 0, null));
            }
        }
        BodyMapTexts texts = BodyMapTexts.current();
        BodyMapModel model = BodyMapData.model(states, current.windowLabel(), texts);
        BodyMuscleMapView view = new BodyMuscleMapView(model, texts);
        Label note = new Label(text("analysis.deep.body.note"));
        note.setWrapText(true);
        note.getStyleClass().add("label-info");
        return new VBox(6, view, note);
    }

    private void showSource(AnalysisPoint point) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle(text("analysis.deep.source.title"));
        alert.setHeaderText(format("analysis.deep.source.header", point.date()));
        StringBuilder body = new StringBuilder();
        body.append(format("analysis.deep.source.value", point.value(), point.unit())).append('\n')
                .append(format("analysis.deep.source.raw", point.rawValue())).append('\n')
                .append(format("analysis.deep.source.samples", point.sampleCount()))
                .append("\n\n").append(text("analysis.deep.source.ids")).append('\n');
        for (String source : point.sourceIds()) {
            body.append("- ").append(source).append('\n');
        }
        body.append('\n').append(text("analysis.deep.source.footer"));
        alert.setContentText(body.toString());
        alert.showAndWait();
    }

    private void export(boolean csv) {
        if (current == null) {
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setInitialFileName(AnalysisExporter.defaultFileName(current, csv ? "csv" : "md"));
        File file = chooser.showSaveDialog(root.getScene() == null ? null : root.getScene().getWindow());
        if (file == null) {
            return;
        }
        try {
            Path path = file.toPath();
            if (csv) {
                AnalysisExporter.writeCsv(current, path);
            } else {
                AnalysisExporter.writeMarkdown(current, path);
            }
            if (root.getScene() != null) {
                Toast.show(root.getScene(), format("analysis.deep.export.done", path));
            }
        } catch (Exception ex) {
            Alert alert = new Alert(Alert.AlertType.ERROR,
                    format("analysis.deep.export.failed", messageOf(ex)));
            alert.showAndWait();
        }
    }

    private String text(String key) {
        return languageManager.getString(key);
    }

    private String format(String key, Object... args) {
        return java.text.MessageFormat.format(text(key), args);
    }

    private static String messageOf(Throwable error) {
        if (error == null) {
            return "";
        }
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }
}