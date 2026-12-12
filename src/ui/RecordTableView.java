package ui;

import javafx.beans.binding.Bindings;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Label;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.cell.PropertyValueFactory;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import ui.components.EmptyState;
import ui.components.SectionHeader;
import model.TrainingSession;
import util.LanguageManager;

import java.util.function.Consumer;

/**
 * 训练记录表格视图（从 MainView 抽出的独立组件）。
 *
 * <p>负责表格列/按钮/标签构建与文案刷新；数据填充由宿主调用 {@link #getItems()}，
 * 用户操作通过回调转给宿主：添加/编辑/删除记录、图表分析、双击查看详情。
 */
public final class RecordTableView {

    private final LanguageManager languageManager = LanguageManager.getInstance();
    private final Runnable onAdd;
    private final Runnable onEdit;
    private final Runnable onDelete;
    private final Runnable onChartAnalysis;
    private final Runnable onRepeatLast;
    private final Runnable onStartLive;
    private final Consumer<TrainingSession> onShowDetails;

    private final TableView<TrainingRecordRow> table = new TableView<>();
    private final ObservableList<TrainingRecordRow> data = FXCollections.observableArrayList();
    private final TableColumn<TrainingRecordRow, String> titleCol = new TableColumn<>();
    private final TableColumn<TrainingRecordRow, String> dateCol = new TableColumn<>();
    private final TableColumn<TrainingRecordRow, String> exerciseCol = new TableColumn<>();
    private final TableColumn<TrainingRecordRow, Double> volumeCol = new TableColumn<>();
    private final TableColumn<TrainingRecordRow, Double> rpeCol = new TableColumn<>();
    private final TableColumn<TrainingRecordRow, Integer> prCol = new TableColumn<>();
    private final SectionHeader tableLabel = new SectionHeader("");
    private final Label tipLabel = new Label();
    private final Button btnAdd = new Button();
    private final Button btnEdit = new Button();
    private final Button btnDelete = new Button();
    private final Button btnChart = new Button();
    private final Button btnRepeat = new Button();
    private final Button btnStartLive = new Button();
    private final TextField keywordField = new TextField();
    private final DatePicker fromPicker = new DatePicker();
    private final DatePicker toPicker = new DatePicker();
    private final Button btnApplyFilter = new Button();
    private final Button btnResetFilter = new Button();
    private Runnable onFilterChanged;
    /** 3.2 主从：右侧记录详情。 */
    private final ui.shell.DetailPane detailPane = new ui.shell.DetailPane();
    /** 3.2.1：可拖动分隔 + 紧凑堆叠。 */
    private final SplitPane recordSplit = new SplitPane();

    public RecordTableView(Runnable onAdd, Runnable onEdit, Runnable onDelete,
                           Runnable onChartAnalysis, Runnable onRepeatLast, Runnable onStartLive,
                           Consumer<TrainingSession> onShowDetails) {
        this.onAdd = onAdd;
        this.onEdit = onEdit;
        this.onDelete = onDelete;
        this.onChartAnalysis = onChartAnalysis;
        this.onRepeatLast = onRepeatLast;
        this.onStartLive = onStartLive;
        this.onShowDetails = onShowDetails;
        buildColumns();
        buildButtons();
        table.getSelectionModel().selectedItemProperty().addListener((obs, oldRow, newRow) -> {
            if (newRow != null) {
                showRecordDetail(newRow);
            }
        });
        detailPane.setOnClose(() -> {
            table.getSelectionModel().clearSelection();
            recordSplit.getItems().remove(detailPane);
        });
        detailPane.showEmpty("detail.empty.title", "detail.empty.hint");
        updateTexts();
    }

    private void buildColumns() {
        titleCol.setCellValueFactory(new PropertyValueFactory<>("title"));
        titleCol.setCellFactory(column -> new TableCell<TrainingRecordRow, String>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty ? null : (item == null || item.isBlank()
                        ? languageManager.getString("training4.record.untitled") : item));
            }
        });
        titleCol.setPrefWidth(130);
        dateCol.setCellValueFactory(new PropertyValueFactory<>("dateStr"));
        dateCol.setPrefWidth(120);
        exerciseCol.setCellValueFactory(new PropertyValueFactory<>("exerciseNames"));
        exerciseCol.setPrefWidth(250);
        volumeCol.setCellValueFactory(new PropertyValueFactory<>("volume"));
        volumeCol.setPrefWidth(120);
        volumeCol.setCellFactory(column -> new TableCell<TrainingRecordRow, Double>() {
            @Override
            protected void updateItem(Double item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : util.Units.formatVolume(item)
                        + " " + util.Units.volumeUnit());
            }
        });
        prCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleObjectProperty<>(
                cell.getValue().getPrCount()));
        prCol.setPrefWidth(60);
        prCol.setMinWidth(56);
        prCol.setCellFactory(column -> new TableCell<TrainingRecordRow, Integer>() {
            @Override
            protected void updateItem(Integer item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null || item <= 0) {
                    setText(null);
                } else {
                    setText("PR " + item);
                }
            }
        });
        rpeCol.setCellValueFactory(new PropertyValueFactory<>("rpe"));
        rpeCol.setPrefWidth(60);
        rpeCol.setMinWidth(56);
        rpeCol.setCellFactory(column -> new TableCell<TrainingRecordRow, Double>() {
            @Override
            protected void updateItem(Double item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null
                        : item <= 0 ? "—" : String.format("%.1f", item));
            }
        });
        table.getColumns().addAll(titleCol, dateCol, exerciseCol, volumeCol, rpeCol, prCol);
        table.setItems(data);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        table.getStyleClass().add("table-view");
        table.setMinWidth(420);
        table.setFixedCellSize(44);
        table.prefHeightProperty().bind(Bindings.createDoubleBinding(
                () -> Math.min(460, Math.max(180, data.size() * 44.0 + 44)), data));
        table.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        table.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        table.setRowFactory(tv -> {
            TableRow<TrainingRecordRow> row = new TableRow<>();
            row.setOnMouseClicked(event -> {
                if (event.getClickCount() == 2 && !row.isEmpty()) {
                    onShowDetails.accept(row.getItem().getSession());
                }
            });
            return row;
        });
    }

    private void buildButtons() {
        // 主操作只有一个：开始现场训练。补录/复用是次要操作，编辑/图表是安静操作，删除单独放右侧。
        btnStartLive.getStyleClass().addAll("modern-button", "button-primary");
        btnStartLive.setId("record-start-live");
        btnStartLive.setOnAction(e -> onStartLive.run());
        btnAdd.getStyleClass().addAll("modern-button", "button-default");
        btnAdd.setOnAction(e -> onAdd.run());
        btnRepeat.getStyleClass().addAll("modern-button", "button-default");
        btnRepeat.setOnAction(e -> onRepeatLast.run());
        btnEdit.getStyleClass().addAll("modern-button", "button-quiet");
        btnEdit.setOnAction(e -> onEdit.run());
        btnChart.getStyleClass().addAll("modern-button", "button-quiet");
        btnChart.setOnAction(e -> onChartAnalysis.run());
        btnDelete.getStyleClass().addAll("modern-button", "button-danger");
        btnDelete.setOnAction(e -> onDelete.run());
        btnApplyFilter.getStyleClass().addAll("modern-button", "button-default");
        btnApplyFilter.setOnAction(e -> fireFilterChanged());
        btnResetFilter.getStyleClass().addAll("modern-button", "button-quiet");
        btnResetFilter.setOnAction(e -> {
            keywordField.clear();
            fromPicker.setValue(null);
            toPicker.setValue(null);
            fireFilterChanged();
        });
        // 回车直接筛选，不必再去点「筛选」
        keywordField.setOnAction(e -> fireFilterChanged());
        keywordField.setPrefWidth(200);
        fromPicker.setPrefWidth(140);
        toPicker.setPrefWidth(140);
        for (Button button : new Button[] {btnStartLive, btnAdd, btnRepeat, btnEdit, btnChart, btnDelete,
                btnApplyFilter, btnResetFilter}) {
            button.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        }
    }

    /** 有数据且尚未选中时选中第一行，让详情区立刻有内容。 */
    public void ensureSelection() {
        if (table.getSelectionModel().getSelectedItem() == null && !data.isEmpty()) {
            table.getSelectionModel().selectFirst();
        }
    }

    /** 右侧详情：本次训练的动作与组明细 + 记录操作。 */
    private void showRecordDetail(TrainingRecordRow row) {
        if (!recordSplit.getItems().contains(detailPane)) {
            recordSplit.getItems().add(detailPane);
            ui.shell.SplitLayoutPersistence.apply(recordSplit, "ui.split.records", 0.62, 0.55);
        }
        detailPane.setVisible(true);
        detailPane.setManaged(true);
        TrainingSession session = row.getSession();
        VBox body = new VBox(12);
        javafx.scene.layout.FlowPane kv = new javafx.scene.layout.FlowPane(10, 10);
        kv.getStyleClass().add("kv-grid");
        kv.getChildren().addAll(kvItem(languageManager.getString("table.column.volume"),
                        util.Units.formatVolume(row.getVolume()) + " " + util.Units.volumeUnit()),
                kvItem(languageManager.getString("table.column.rpe"),
                        row.getRpe() <= 0 ? "—" : String.format(java.util.Locale.ROOT, "%.1f", row.getRpe())),
                kvItem(languageManager.getString("table.column.pr"), "PR " + row.getPrCount()));
        body.getChildren().add(kv);

        Label section = new Label(languageManager.getString("training3.record.composition"));
        section.getStyleClass().add("v2-h3");
        body.getChildren().add(section);
        VBox records = new VBox(6);
        if (session != null) {
            for (model.TrainingRecord record : session.getRecords()) {
                VBox line = new VBox(2);
                line.getStyleClass().add("today-advice");
                Label name = new Label(record.getExercise().getName());
                name.getStyleClass().add("today-list-title");
                StringBuilder sets = new StringBuilder();
                for (model.TrainingSet set : record.getSets()) {
                    if (sets.length() > 0) {
                        sets.append("  ·  ");
                    }
                    sets.append(util.Units.formatWeightCompact(set.getWeight())).append("kg × ").append(set.getReps());
                    if (set.getRir() != null) {
                        sets.append("  RIR ").append(String.format(java.util.Locale.ROOT, "%.1f", set.getRir()));
                    }
                    if (set.getRpe() != null) {
                        sets.append("  RPE ").append(String.format(java.util.Locale.ROOT, "%.1f", set.getRpe()));
                    }
                }
                Label setsLabel = new Label(sets.toString());
                setsLabel.getStyleClass().add("today-list-meta");
                setsLabel.setWrapText(true);
                line.getChildren().addAll(name, setsLabel);
                records.getChildren().add(line);
            }
        }
        body.getChildren().add(records);

        Button view = new Button(languageManager.getString("btn.view.details"));
        view.getStyleClass().addAll("modern-button", "button-secondary");
        view.setOnAction(e -> {
            if (session != null) {
                onShowDetails.accept(session);
            }
        });
        Button edit = new Button(languageManager.getString("btn.edit.training"));
        edit.getStyleClass().addAll("modern-button", "button-secondary");
        edit.setOnAction(e -> onEdit.run());
        Button delete = new Button(languageManager.getString("btn.delete.training"));
        delete.getStyleClass().addAll("modern-button", "button-danger");
        delete.setOnAction(e -> onDelete.run());
        detailPane.show(row.getTitle(), row.getDateStr(), body, view, edit, delete);
    }

    private Node kvItem(String key, String value) {
        VBox item = new VBox(2);
        item.getStyleClass().add("kv-item");
        Label k = new Label(key);
        k.getStyleClass().add("kv-key");
        Label v = new Label(value);
        v.getStyleClass().add("kv-value");
        item.getChildren().addAll(k, v);
        return item;
    }

    SplitPane recordSplitForTesting() {
        return recordSplit;
    }

    TableView<TrainingRecordRow> tableForTesting() {
        return table;
    }

    /** 构建视图：筛选/操作 + 记录表 + 详情。 */
    public Node createView() {
        VBox vbox = new VBox(10);
        tipLabel.getStyleClass().add("label-tip");
        javafx.scene.layout.Region spacer = new javafx.scene.layout.Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        javafx.scene.layout.FlowPane buttonBar = new javafx.scene.layout.FlowPane(8, 8,
                btnStartLive, btnAdd, btnRepeat, btnEdit, btnChart, btnDelete);
        buttonBar.setAlignment(Pos.CENTER_LEFT);

        javafx.scene.layout.FlowPane filterBar = new javafx.scene.layout.FlowPane(8, 8);
        filterBar.setAlignment(Pos.CENTER_LEFT);
        filterBar.getChildren().addAll(keywordField, fromPicker, toPicker, btnApplyFilter, btnResetFilter);

        tableLabel.getStyleClass().add("v2-h3");
        VBox master = new VBox(10, buttonBar, filterBar, table);
        master.getStyleClass().add("master-list");
        master.setMinWidth(440);
        table.setMinWidth(420);
        detailPane.setMinWidth(320);
        recordSplit.getItems().setAll(master, detailPane);
        recordSplit.getStyleClass().add("training-split");
        // 详情不再固定 pref 宽度：让 0.62 的分隔真实生效，而不是被详情内容撑开
        SplitPane.setResizableWithParent(detailPane, Boolean.TRUE);
        ui.shell.SplitLayoutPersistence.install(recordSplit, "ui.split.records", 0.62, 0.55);
        vbox.widthProperty().addListener((obs, oldWidth, newWidth) -> {
            boolean narrow = newWidth.doubleValue() > 0 && newWidth.doubleValue() < 960;
            javafx.geometry.Orientation target = narrow ? javafx.geometry.Orientation.VERTICAL
                    : javafx.geometry.Orientation.HORIZONTAL;
            if (recordSplit.getOrientation() != target) {
                recordSplit.setOrientation(target);
                ui.shell.SplitLayoutPersistence.apply(recordSplit, "ui.split.records", 0.62, 0.55);
            }
        });
        javafx.application.Platform.runLater(() -> {
            boolean narrow = vbox.getWidth() > 0 && vbox.getWidth() < 960;
            recordSplit.setOrientation(narrow ? javafx.geometry.Orientation.VERTICAL
                    : javafx.geometry.Orientation.HORIZONTAL);
            vbox.applyCss();
            vbox.layout();
            ui.shell.SplitLayoutPersistence.apply(recordSplit, "ui.split.records", 0.62, 0.55);
        });
        vbox.getChildren().addAll(tableLabel, recordSplit);
        VBox.setVgrow(recordSplit, Priority.ALWAYS);
        return vbox;
    }
    /** 设置筛选变化回调（宿主重新加载表格数据）。 */
    public void setOnFilterChanged(Runnable onFilterChanged) {
        this.onFilterChanged = onFilterChanged;
    }

    public String getFilterKeyword() {
        return keywordField.getText();
    }

    public java.time.LocalDate getFilterFrom() {
        return fromPicker.getValue();
    }

    public java.time.LocalDate getFilterTo() {
        return toPicker.getValue();
    }

    /** 快捷键 Ctrl+F：聚焦筛选输入框。 */
    public void focusFilter() {
        keywordField.requestFocus();
        keywordField.selectAll();
    }

    private void fireFilterChanged() {
        if (onFilterChanged != null) {
            onFilterChanged.run();
        }
    }

    /** 表格数据（宿主负责填充）。 */
    public ObservableList<TrainingRecordRow> getItems() {
        return data;
    }

    /** 表格控件（用于读取/监听选择状态）。 */
    public TableView<TrainingRecordRow> getTableView() {
        return table;
    }

    /** 语言切换后刷新列名、按钮、标签和空表提示。 */
    public void updateTexts() {
        tableLabel.setTitle(languageManager.getString("table.label.training.records"));
        tipLabel.setText(languageManager.getString("table.tip.training.records"));
        titleCol.setText(languageManager.getString("label.training.title"));
        dateCol.setText(languageManager.getString("table.column.date"));
        exerciseCol.setText(languageManager.getString("table.column.exercise"));
        volumeCol.setText(languageManager.getString("table.column.volume"));
        rpeCol.setText(languageManager.getString("table.column.rpe"));
        btnAdd.setText(languageManager.getString("btn.add.training"));
        btnEdit.setText(languageManager.getString("btn.edit.training"));
        btnDelete.setText(languageManager.getString("btn.delete.training"));
        btnChart.setText(languageManager.getString("btn.chart.analysis"));
        btnRepeat.setText(languageManager.getString("button.repeat.last"));
        btnStartLive.setText(languageManager.getString("button.start.live"));
        prCol.setText(languageManager.getString("table.column.pr"));
        keywordField.setPromptText(languageManager.getString("filter.exercise.placeholder"));
        fromPicker.setPromptText(languageManager.getString("filter.date.from"));
        toPicker.setPromptText(languageManager.getString("filter.date.to"));
        btnApplyFilter.setText(languageManager.getString("button.filter.apply"));
        btnResetFilter.setText(languageManager.getString("button.filter.reset"));
        // M1-02：训练记录页空状态迁移到统一组件（EmptyState）
        table.setPlaceholder(new EmptyState(languageManager.getString("table.empty.placeholder"), ""));
    }
}
