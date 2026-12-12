package ui;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.beans.binding.Bindings;
import javafx.scene.layout.Region;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TableColumn;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.cell.PropertyValueFactory;
import javafx.scene.layout.HBox;
import javafx.scene.control.SplitPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import util.LanguageManager;

import service.PlannedWorkoutStore;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * 训练计划列表视图（从 MainView 抽出的独立组件）。
 *
 * <p>负责表格的构建、列/按钮文案刷新，以及把用户操作通过回调转给宿主页面：
 * 查看详情、从模板创建、删除计划、刷新列表、提示框。
 * 数据填充仍由宿主（MainView）完成：调用 {@link #getItems()} 增删后由 TableView 自动刷新。
 */
public final class PlanTableView {

    /** 训练计划页日程表行：保留用户实际选中的完整日程对象，启动训练不再按日期回查。 */
    public record ScheduleRow(PlannedWorkoutStore.ScheduledWorkout workout, LocalDate date,
                              String name, String dateText, String focus, String exercises) {
        public String uuid() {
            return workout == null ? null : workout.uuid();
        }

        public int revision() {
            return workout == null ? 0 : workout.revision();
        }
    }

    /** 日程操作回调：传入行对应的完整稳定日程（含 UUID/revision），不是日期。 */
    @FunctionalInterface
    public interface ScheduleAction {
        void accept(PlannedWorkoutStore.ScheduledWorkout workout);
    }

    private final LanguageManager languageManager = LanguageManager.getInstance();
    private final AlertSink alertSink;
    private final Consumer<String> onShowDetails;
    private final Runnable onFreeCreate;
    private final Runnable onCreateFromTemplate;
    private final Runnable onDeletePlan;
    private final Runnable onRefresh;
    private final Runnable onGeneratePlan;
    private final Runnable onWeeklyPlan;
    private final ScheduleAction onScheduleOpen;
    private final ScheduleAction onScheduleEdit;
    private final ScheduleAction onScheduleDelete;

    private final TableView<TrainingPlanRow> table = new TableView<>();
    private final ObservableList<TrainingPlanRow> data = FXCollections.observableArrayList();
    private Runnable onManageExercises;
    private Runnable onCalendar;
    private Runnable onCyclePlan;
    private final TableView<ScheduleRow> scheduleTable = new TableView<>();
    private final ObservableList<ScheduleRow> scheduleData = FXCollections.observableArrayList();
    private final TableColumn<ScheduleRow, String> scheduleNameCol = new TableColumn<>();
    private final TableColumn<ScheduleRow, String> scheduleDateCol = new TableColumn<>();
    private final TableColumn<ScheduleRow, String> scheduleFocusCol = new TableColumn<>();
    private final TableColumn<ScheduleRow, String> scheduleExercisesCol = new TableColumn<>();
    private final Label scheduleLabel = new Label();
    private final TableColumn<TrainingPlanRow, String> nameCol = new TableColumn<>();
    private final TableColumn<TrainingPlanRow, Integer> exerciseCountCol = new TableColumn<>();
    private final TableColumn<TrainingPlanRow, Integer> sessionCountCol = new TableColumn<>();
    private final Label tableLabel = new Label();
    private final Label tipLabel = new Label();
    private final Button btnViewDetails = new Button();
    private final Button btnCreateFromTemplate = new Button();
    private final Button btnDeletePlan = new Button();
    private final MenuButton menuMore = new MenuButton();
    private final MenuItem menuWeeklyPlan = new MenuItem();
    private final MenuItem menuRefresh = new MenuItem();
    private final MenuItem menuDeletePlan = new MenuItem();
    private final MenuItem menuDeleteSchedule = new MenuItem();
    private final Button btnGeneratePlan = new Button();
    private final Button btnManageExercises = new Button();
    private final Button btnCalendar = new Button();
    private final Button btnCyclePlan = new Button();
    /** 日程为空时代替表格显示：一句说明 + 一个能直接开始的按钮。 */
    private final ui.components.EmptyState scheduleEmpty = new ui.components.EmptyState("", "");
    private boolean scheduleViewBuilt;
    private boolean scheduleLoading;
    private String scheduleError;
    private final Button btnEmptyGenerate = new Button();
    private final Button btnEditSchedule = new Button();
    private final Button btnDeleteSchedule = new Button();
    /** 3.2 主从：右侧计划详情（页内，不再全部依赖弹窗）。 */
    private final ui.shell.DetailPane detailPane = new ui.shell.DetailPane();
    private final TableView<ExerciseRow> exerciseTable = new TableView<>();
    private final ObservableList<ExerciseRow> exerciseRows = FXCollections.observableArrayList();
    private final TableColumn<ExerciseRow, String> exNameCol = new TableColumn<>();
    private final TableColumn<ExerciseRow, String> exGroupCol = new TableColumn<>();
    private final TableColumn<ExerciseRow, String> exPlanCol = new TableColumn<>();
    private java.util.function.Function<String, model.TrainingPlan> planLoader;
    private boolean embedded;

    /** 3.2.1：计划库与训练日程拆成两个工作区，各自独立主从。 */
    private final SplitPane planSplit = new SplitPane();
    private final SplitPane scheduleSplit = new SplitPane();
    private final ui.shell.DetailPane scheduleDetailPane = new ui.shell.DetailPane();
    private final HBox scheduleWeekStrip = new HBox(6);
    private List<PlannedWorkoutStore.ScheduledWorkout> scheduleWorkouts = List.of();
    private final Label scheduleCaption = new Label();

    /** 计划详情里的一个动作行。 */
    public record ExerciseRow(String name, String group, String planText) {
    }

    public PlanTableView(Consumer<String> onShowDetails,
                         Runnable onFreeCreate,
                         Runnable onCreateFromTemplate,
                         Runnable onDeletePlan,
                         Runnable onRefresh, Runnable onGeneratePlan, Runnable onWeeklyPlan,
                         ScheduleAction onScheduleOpen,
                         ScheduleAction onScheduleEdit,
                         ScheduleAction onScheduleDelete,
                         Runnable onManageExercises, Runnable onCalendar, Runnable onCyclePlan,
                         AlertSink alertSink) {
        this.onShowDetails = onShowDetails;
        this.onFreeCreate = onFreeCreate;
        this.onCreateFromTemplate = onCreateFromTemplate;
        this.onDeletePlan = onDeletePlan;
        this.onRefresh = onRefresh;
        this.onGeneratePlan = onGeneratePlan;
        this.onWeeklyPlan = onWeeklyPlan;
        this.onScheduleOpen = onScheduleOpen;
        this.onScheduleEdit = onScheduleEdit;
        this.onScheduleDelete = onScheduleDelete;
        this.onManageExercises = onManageExercises;
        this.onCalendar = onCalendar;
        this.onCyclePlan = onCyclePlan;
        this.alertSink = alertSink;
        buildColumns();
        buildScheduleTable();
        buildButtons();
        buildExerciseTable();
        table.getSelectionModel().selectedItemProperty().addListener((obs, oldRow, newRow) -> {
            if (newRow != null) {
                showPlanDetail(newRow);
            }
        });
        detailPane.setOnClose(this::collapsePlanDetail);
        scheduleDetailPane.setOnClose(this::collapseScheduleDetail);
        updateTexts();
    }

    private void buildColumns() {
        nameCol.setCellValueFactory(new PropertyValueFactory<>("planName"));
        nameCol.setPrefWidth(190);
        nameCol.setMinWidth(150);
        exerciseCountCol.setCellValueFactory(new PropertyValueFactory<>("exerciseCount"));
        exerciseCountCol.setPrefWidth(86);
        exerciseCountCol.setMinWidth(76);
        sessionCountCol.setCellValueFactory(new PropertyValueFactory<>("sessionCount"));
        sessionCountCol.setPrefWidth(86);
        sessionCountCol.setMinWidth(76);
        table.getColumns().addAll(nameCol, exerciseCountCol, sessionCountCol);
        table.setItems(data);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        table.getStyleClass().add("table-view");
        table.setFixedCellSize(40);
        table.setMinWidth(360);
        table.prefHeightProperty().bind(Bindings.createDoubleBinding(
                () -> Math.max(1, Math.min(6, data.size())) * 40.0 + 48, data));
        table.setMinHeight(Region.USE_PREF_SIZE);
        table.setMaxHeight(Region.USE_PREF_SIZE);
        table.setRowFactory(tv -> {
            TableRow<TrainingPlanRow> row = new TableRow<>();
            row.setOnMouseClicked(event -> {
                if (event.getClickCount() == 2 && !row.isEmpty()) {
                    onShowDetails.accept(row.getItem().getPlanName());
                }
            });
            return row;
        });
    }

    private void buildScheduleTable() {
        scheduleNameCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(cell.getValue().name()));
        scheduleNameCol.setPrefWidth(150);
        scheduleDateCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(cell.getValue().dateText()));
        scheduleDateCol.setPrefWidth(130);
        scheduleFocusCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(cell.getValue().focus()));
        scheduleFocusCol.setPrefWidth(110);
        scheduleExercisesCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(cell.getValue().exercises()));
        scheduleExercisesCol.setPrefWidth(420);
        scheduleTable.getColumns().addAll(scheduleNameCol, scheduleDateCol, scheduleFocusCol, scheduleExercisesCol);
        scheduleTable.setItems(scheduleData);
        scheduleTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        scheduleTable.getStyleClass().add("table-view");
        scheduleTable.setFixedCellSize(40);
        scheduleTable.prefHeightProperty().bind(Bindings.createDoubleBinding(
                () -> Math.max(1, Math.min(6, scheduleData.size())) * 40.0 + 48, scheduleData));
        scheduleTable.setMinHeight(Region.USE_PREF_SIZE);
        scheduleTable.setMaxHeight(Region.USE_PREF_SIZE);
        scheduleTable.setRowFactory(tv -> {
            TableRow<ScheduleRow> row = new TableRow<>();
            row.itemProperty().addListener((obs, oldItem, newItem) -> applyPastStyle(row, newItem));
            row.setOnMouseClicked(event -> {
                if (event.getClickCount() == 2 && !row.isEmpty()) {
                    onScheduleOpen.accept(row.getItem().workout());
                }
            });
            javafx.scene.control.ContextMenu menu = new javafx.scene.control.ContextMenu();
            javafx.scene.control.MenuItem editItem = new javafx.scene.control.MenuItem(
                    languageManager.getString("plan.schedule.edit"));
            editItem.setOnAction(e -> {
                if (!row.isEmpty()) {
                    onScheduleEdit.accept(row.getItem().workout());
                }
            });
            javafx.scene.control.MenuItem deleteItem = new javafx.scene.control.MenuItem(
                    languageManager.getString("plan.schedule.delete"));
            deleteItem.setOnAction(e -> {
                if (!row.isEmpty()) {
                    onScheduleDelete.accept(row.getItem().workout());
                }
            });
            menu.getItems().addAll(editItem, deleteItem);
            row.setContextMenu(menu);
            return row;
        });
    }

    private void buildButtons() {
        // 这一页的主操作是新建计划；其余入口降为次要/安静，破坏性操作收进「更多」
        btnViewDetails.getStyleClass().addAll("modern-button", "button-primary");
        btnViewDetails.setOnAction(e -> onFreeCreate.run());
        btnCreateFromTemplate.getStyleClass().addAll("modern-button", "button-default");
        btnCreateFromTemplate.setOnAction(e -> onCreateFromTemplate.run());
        btnGeneratePlan.getStyleClass().addAll("modern-button", "button-default");
        btnGeneratePlan.setOnAction(e -> onGeneratePlan.run());
        btnManageExercises.getStyleClass().addAll("modern-button", "button-quiet");
        btnManageExercises.setOnAction(e -> onManageExercises.run());
        btnDeletePlan.setOnAction(e -> onDeletePlan.run());
        menuMore.getStyleClass().addAll("modern-button", "button-quiet");
        menuWeeklyPlan.setOnAction(e -> onWeeklyPlan.run());
        menuRefresh.setOnAction(e -> onRefresh.run());
        menuDeletePlan.setOnAction(e -> btnDeletePlan.fire());
        menuDeleteSchedule.setOnAction(e -> btnDeleteSchedule.fire());
        menuMore.getItems().addAll(menuWeeklyPlan, menuRefresh,
                new javafx.scene.control.SeparatorMenuItem(), menuDeletePlan, menuDeleteSchedule);
        btnCalendar.getStyleClass().addAll("modern-button", "button-default");
        btnCalendar.setOnAction(e -> onCalendar.run());
        btnCyclePlan.getStyleClass().addAll("modern-button", "button-default");
        btnCyclePlan.setOnAction(e -> onCyclePlan.run());
        btnEditSchedule.getStyleClass().addAll("modern-button", "button-default");
        btnEditSchedule.setOnAction(e -> {
            ScheduleRow selected = scheduleTable.getSelectionModel().getSelectedItem();
            if (selected == null) {
                alertSink.show(javafx.scene.control.Alert.AlertType.WARNING,
                        "alert.title.warning", "plan.schedule.select.first");
            } else {
                onScheduleEdit.accept(selected.workout());
            }
        });
        btnDeleteSchedule.setOnAction(e -> {
            ScheduleRow selected = scheduleTable.getSelectionModel().getSelectedItem();
            if (selected == null) {
                alertSink.show(javafx.scene.control.Alert.AlertType.WARNING,
                        "alert.title.warning", "plan.schedule.select.first");
            } else {
                onScheduleDelete.accept(selected.workout());
            }
        });
        btnEmptyGenerate.setId("plan-schedule-empty-action");
        btnEmptyGenerate.getStyleClass().addAll("modern-button", "button-default");
        btnEmptyGenerate.setOnAction(e -> onGeneratePlan.run());
        scheduleEmpty.setActionButton(btnEmptyGenerate);
        for (Button button : new Button[] {btnViewDetails, btnCreateFromTemplate, btnGeneratePlan,
                btnManageExercises, btnCalendar, btnCyclePlan, btnEditSchedule}) {
            button.setMinWidth(Region.USE_PREF_SIZE);
        }
        menuMore.setMinWidth(Region.USE_PREF_SIZE);
    }

    private void buildExerciseTable() {
        exNameCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(cell.getValue().name()));
        exNameCol.setPrefWidth(220);
        exGroupCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(cell.getValue().group()));
        exGroupCol.setPrefWidth(90);
        exPlanCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(cell.getValue().planText()));
        exPlanCol.setPrefWidth(220);
        exerciseTable.getColumns().addAll(exNameCol, exGroupCol, exPlanCol);
        exerciseTable.setItems(exerciseRows);
        exerciseTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        exerciseTable.getStyleClass().add("table-view");
        exerciseTable.setFixedCellSize(36);
        exerciseTable.prefHeightProperty().bind(Bindings.createDoubleBinding(
                () -> Math.max(3, Math.min(6, exerciseRows.size())) * 36.0 + 44, exerciseRows));
        exerciseTable.setMinHeight(Region.USE_PREF_SIZE);
        exerciseTable.setMaxHeight(Region.USE_PREF_SIZE);
    }

    /** 有数据且尚未选中时选中第一行，让详情区立刻有内容。 */
    public void ensureSelection() {
        if (table.getSelectionModel().getSelectedItem() == null && !data.isEmpty()) {
            table.getSelectionModel().selectFirst();
        }
    }

    /** 计划详情由宿主提供计划定义（数据库读取）；测试可不设。 */
    public void setPlanLoader(java.util.function.Function<String, model.TrainingPlan> planLoader) {
        this.planLoader = planLoader;
    }

    /** 是否嵌入工作空间（由 TrainingWorkspace 承载页头与滚动）。 */
    public void setEmbedded(boolean embedded) {
        this.embedded = embedded;
    }

    /** 右侧详情：计划概览 + 动作安排 + 计划操作。 */
    private void showPlanDetail(TrainingPlanRow row) {
        ensurePlanDetail();
        if (row == null) {
            detailPane.showEmpty("detail.empty.title", "detail.empty.hint");
            return;
        }
        VBox body = new VBox(12);
        javafx.scene.layout.FlowPane kv = new javafx.scene.layout.FlowPane(10, 10);
        kv.getStyleClass().add("kv-grid");
        kv.getChildren().addAll(kvItem(languageManager.getString("table.column.exercise.count"),
                        String.valueOf(row.getExerciseCount())),
                kvItem(languageManager.getString("table.column.session.count"),
                        String.valueOf(row.getSessionCount())));
        body.getChildren().add(kv);

        model.TrainingPlan detail = planLoader == null ? null : planLoader.apply(row.getPlanName());
        exerciseRows.clear();
        if (detail != null) {
            java.time.LocalDate today = java.time.LocalDate.now();
            for (model.Exercise exercise : detail.getExercises()) {
                List<model.TrainingSet> planned = detail.getPlannedSets(exercise.getName());
                StringBuilder planText = new StringBuilder();
                int index = 0;
                for (model.TrainingSet set : planned) {
                    if (index++ > 0) {
                        planText.append(" · ");
                    }
                    if (set.getReps() > 0) {
                        planText.append(util.Units.formatWeightCompact(set.getWeight())).append("kg × ")
                                .append(set.getReps());
                    } else {
                        planText.append("—");
                    }
                }
                exerciseRows.add(new ExerciseRow(exercise.getName(),
                        exercise.getMuscleGroup() == null ? "" : exercise.getMuscleGroup().getDescription(),
                        planText.length() == 0 ? languageManager.getString("training3.plan.no.sets") : planText.toString()));
            }
        }
        Label section = new Label(languageManager.getString("training3.plan.exercises"));
        section.getStyleClass().add("v2-h3");
        body.getChildren().addAll(section, exerciseTable);

        Button view = new Button(languageManager.getString("btn.view.details"));
        view.getStyleClass().addAll("modern-button", "button-secondary");
        view.setOnAction(e -> onShowDetails.accept(row.getPlanName()));
        Button delete = new Button(languageManager.getString("btn.delete.plan"));
        delete.getStyleClass().addAll("modern-button", "button-danger");
        delete.setOnAction(e -> {
            onDeletePlan.run();
            detailPane.showEmpty("detail.empty.title", "detail.empty.hint");
        });
        detailPane.show(row.getPlanName(),
                java.text.MessageFormat.format(languageManager.getString("training3.plan.subtitle"),
                        row.getExerciseCount(), row.getSessionCount()),
                body, view, delete);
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

    /** 计划库：左侧长期计划列表 + 右侧计划版本/动作编排详情。 */
    public Node createPlanLibraryView() {
        VBox vbox = new VBox(12);
        vbox.getStyleClass().add("training-section");

        tableLabel.getStyleClass().add("v2-h3");
        tipLabel.getStyleClass().add("label-tip");
        FlowPane actionRow = new FlowPane(8, 8, btnViewDetails, btnCreateFromTemplate,
                btnGeneratePlan, btnManageExercises, menuMore);
        actionRow.setAlignment(Pos.CENTER_LEFT);

        VBox master = new VBox(10, actionRow, table);
        master.getStyleClass().add("master-list");
        master.setMinWidth(380);
        table.setMinWidth(360);
        detailPane.setMinWidth(320);

        planSplit.getItems().setAll(master, detailPane);
        planSplit.getStyleClass().add("training-split");
        SplitPane.setResizableWithParent(detailPane, Boolean.TRUE);
        ui.shell.SplitLayoutPersistence.install(planSplit, "ui.split.plans", 0.42, 0.5);
        vbox.getChildren().addAll(tableLabel, tipLabel, planSplit);
        VBox.setVgrow(planSplit, Priority.ALWAYS);
        vbox.widthProperty().addListener((obs, oldWidth, newWidth) -> {
            boolean narrow = newWidth.doubleValue() > 0 && newWidth.doubleValue() < 960;
            javafx.geometry.Orientation target = narrow ? javafx.geometry.Orientation.VERTICAL
                    : javafx.geometry.Orientation.HORIZONTAL;
            if (planSplit.getOrientation() != target) {
                planSplit.setOrientation(target);
                ui.shell.SplitLayoutPersistence.apply(planSplit, "ui.split.plans", 0.42, 0.5);
            }
        });
        onRefresh.run();
        if (!data.isEmpty()) {
            table.getSelectionModel().selectFirst();
        } else {
            detailPane.showEmpty("detail.empty.title", "detail.empty.hint");
        }
        return vbox;
    }

    /** 训练日程：周历 + 日程列表 + 选中日程的处方详情。 */
    TableView<ScheduleRow> scheduleTableForTesting() {
        return scheduleTable;
    }

    SplitPane scheduleSplitForTesting() {
        return scheduleSplit;
    }

    public Node createScheduleView() {
        VBox vbox = new VBox(12);
        vbox.getStyleClass().add("training-section");

        Label weekTitle = new Label(languageManager.getString("training4.week.title"));
        weekTitle.getStyleClass().add("v2-h3");
        Region headSpacer = new Region();
        HBox.setHgrow(headSpacer, Priority.ALWAYS);
        Button calendar = new Button(languageManager.getString("training4.calendar"));
        calendar.getStyleClass().addAll("modern-button", "button-secondary");
        calendar.setMinWidth(Region.USE_PREF_SIZE);
        calendar.setOnAction(e -> onCalendar.run());
        Button cycle = new Button(languageManager.getString("training4.cycle"));
        cycle.getStyleClass().addAll("modern-button", "button-quiet");
        cycle.setMinWidth(Region.USE_PREF_SIZE);
        cycle.setOnAction(e -> onCyclePlan.run());
        HBox weekHead = new HBox(8, weekTitle, headSpacer, cycle, calendar);
        weekHead.setAlignment(Pos.CENTER_LEFT);

        scheduleWeekStrip.getStyleClass().add("schedule-week");
        scheduleWeekStrip.setFillHeight(true);

        scheduleCaption.getStyleClass().add("v2-muted");
        scheduleTable.setMinWidth(420);
        scheduleTable.setPrefWidth(460);
        scheduleTable.getSelectionModel().selectedItemProperty().addListener((obs, oldRow, newRow) -> {
            if (newRow != null) {
                showScheduleDetail(newRow);
            }
        });
        scheduleDetailPane.setMinWidth(320);
        VBox scheduleMaster = new VBox(8, scheduleCaption, scheduleTable, scheduleEmpty);
        scheduleMaster.getStyleClass().add("master-list");
        scheduleMaster.setMinWidth(400);
        scheduleSplit.getItems().setAll(scheduleMaster, scheduleDetailPane);
        scheduleSplit.getStyleClass().add("training-split");
        SplitPane.setResizableWithParent(scheduleDetailPane, Boolean.TRUE);
        ui.shell.SplitLayoutPersistence.install(scheduleSplit, "ui.split.schedule", 0.46, 0.52);

        vbox.getChildren().addAll(weekHead, scheduleWeekStrip, scheduleSplit);
        VBox.setVgrow(scheduleSplit, Priority.ALWAYS);
        vbox.widthProperty().addListener((obs, oldWidth, newWidth) -> {
            boolean narrow = newWidth.doubleValue() > 0 && newWidth.doubleValue() < 960;
            javafx.geometry.Orientation target = narrow ? javafx.geometry.Orientation.VERTICAL
                    : javafx.geometry.Orientation.HORIZONTAL;
            if (scheduleSplit.getOrientation() != target) {
                scheduleSplit.setOrientation(target);
                ui.shell.SplitLayoutPersistence.apply(scheduleSplit, "ui.split.schedule", 0.46, 0.52);
            }
        });
        scheduleViewBuilt = true;
        updateScheduleEmptyState();
        renderWeek();
        selectDefaultSchedule();
        return vbox;
    }

    /** 兼容旧入口：默认展示计划库。 */
    public Node createView() {
        return createPlanLibraryView();
    }

    /** 详情关闭：移出 SplitPane，把宽度还给列表。 */
    private void collapsePlanDetail() {
        table.getSelectionModel().clearSelection();
        planSplit.getItems().remove(detailPane);
    }

    private void collapseScheduleDetail() {
        scheduleTable.getSelectionModel().clearSelection();
        scheduleSplit.getItems().remove(scheduleDetailPane);
    }

    private void ensurePlanDetail() {
        if (!planSplit.getItems().contains(detailPane)) {
            planSplit.getItems().add(detailPane);
            ui.shell.SplitLayoutPersistence.apply(planSplit, "ui.split.plans", 0.42, 0.5);
        }
        detailPane.setVisible(true);
        detailPane.setManaged(true);
    }

    private void ensureScheduleDetail() {
        if (!scheduleSplit.getItems().contains(scheduleDetailPane)) {
            scheduleSplit.getItems().add(scheduleDetailPane);
            ui.shell.SplitLayoutPersistence.apply(scheduleSplit, "ui.split.schedule", 0.46, 0.52);
        }
        scheduleDetailPane.setVisible(true);
        scheduleDetailPane.setManaged(true);
    }

    /** 紧凑窗口切上下堆叠，详情仍然可用（不隐藏业务能力）。 */
    private void applySplitOrientation(SplitPane split, double widePosition, double narrowPosition) {
        Runnable update = () -> {
            boolean narrow = split.getWidth() > 0 && split.getWidth() < 960;
            split.setOrientation(narrow ? javafx.geometry.Orientation.VERTICAL
                    : javafx.geometry.Orientation.HORIZONTAL);
            if (!split.getItems().isEmpty()) {
                split.setDividerPositions(narrow ? narrowPosition : widePosition);
            }
        };
        split.widthProperty().addListener((obs, oldWidth, newWidth) -> update.run());
        javafx.application.Platform.runLater(update);
    }

    /** 周历：只呈现日期与安排数；不把“过去”伪造成“已完成”。 */
    private void renderWeek() {
        if (scheduleWeekStrip == null) {
            return;
        }
        scheduleWeekStrip.getChildren().clear();
        LocalDate today = LocalDate.now();
        LocalDate monday = today.with(java.time.DayOfWeek.MONDAY);
        Locale locale = languageManager.getCurrentLanguage().getLocale();
        for (int i = 0; i < 7; i++) {
            LocalDate day = monday.plusDays(i);
            int count = 0;
            for (PlannedWorkoutStore.ScheduledWorkout workout : scheduleWorkouts) {
                if (workout != null && day.equals(workout.date())) {
                    count++;
                }
            }
            VBox cell = new VBox(2);
            cell.getStyleClass().add("schedule-day");
            if (day.equals(today)) {
                cell.getStyleClass().add("schedule-day-today");
            }
            Label dow = new Label(day.getDayOfWeek().getDisplayName(
                    java.time.format.TextStyle.SHORT, locale));
            dow.getStyleClass().add("schedule-day-dow");
            Label num = new Label(String.valueOf(day.getDayOfMonth()));
            num.getStyleClass().add("schedule-day-num");
            Label stat = new Label(count > 0
                    ? java.text.MessageFormat.format(languageManager.getString("training4.week.count"), count)
                    : languageManager.getString("training4.week.rest"));
            stat.getStyleClass().add("schedule-day-stat");
            cell.getChildren().addAll(dow, num, stat);
            HBox.setHgrow(cell, Priority.ALWAYS);
            cell.setMaxWidth(Double.MAX_VALUE);
            cell.setOnMouseClicked(event -> {
                for (ScheduleRow row : scheduleData) {
                    if (day.equals(row.date())) {
                        scheduleTable.getSelectionModel().select(row);
                        scheduleTable.scrollTo(row);
                        return;
                    }
                }
                ensureScheduleDetail();
                scheduleDetailPane.showEmpty("training4.schedule.day.empty.title", "training4.schedule.day.empty.hint");
            });
            scheduleWeekStrip.getChildren().add(cell);
        }
    }

    /** 处方详情：动作、组次、重量、RPE；操作直接复用宿主回调。 */
    private void showScheduleDetail(ScheduleRow row) {
        ensureScheduleDetail();
        PlannedWorkoutStore.ScheduledWorkout workout = row.workout();
        VBox body = new VBox(12);
        List<PlannedWorkoutStore.PlannedExercise> scheduledExercises = scheduleExercises(workout);
        int sets = 0;
        int exercises = scheduledExercises.size();
        for (PlannedWorkoutStore.PlannedExercise exercise : scheduledExercises) {
            sets += Math.max(0, exercise.sets());
        }
        FlowPane kv = new FlowPane(10, 10);
        kv.getStyleClass().add("kv-grid");
        kv.getChildren().addAll(kvItem(languageManager.getString("training4.kpi.sets"), String.valueOf(sets)),
                kvItem(languageManager.getString("training4.kpi.exercises"), String.valueOf(exercises)),
                kvItem(languageManager.getString("training4.kpi.estimate"),
                        sets <= 0 ? "—" : String.valueOf(Math.max(10, sets * 4 + 10) + " min")));
        body.getChildren().add(kv);

        Label rxTitle = new Label(languageManager.getString("training4.rx.title"));
        rxTitle.getStyleClass().add("v2-h3");
        body.getChildren().add(rxTitle);
        VBox rxRows = new VBox(0);
        rxRows.getStyleClass().add("rx-table");
        HBox head = new HBox(8);
        head.getStyleClass().add("rx-head");
        head.getChildren().addAll(rxCell(languageManager.getString("training4.rx.exercise"), 0),
                rxCell(languageManager.getString("training4.rx.sets"), 1),
                rxCell(languageManager.getString("training4.rx.weight"), 2),
                rxCell(languageManager.getString("training4.rx.rpe"), 3));
        rxRows.getChildren().add(head);
        if (!scheduledExercises.isEmpty()) {
            for (PlannedWorkoutStore.PlannedExercise exercise : scheduledExercises) {
                HBox line = new HBox(8);
                line.getStyleClass().add("rx-row");
                line.getChildren().addAll(
                        rxCell(exercise.name(), 0),
                        rxCell(exercise.sets() + " × " + exercise.reps(), 1),
                        rxCell(exercise.weight() > 0
                                ? util.Units.formatWeightCompact(exercise.weight()) + " " + util.Units.weightUnit() : "—", 2),
                        rxCell(String.format(Locale.ROOT, "%.1f", exercise.rpe()), 3));
                rxRows.getChildren().add(line);
            }
        }
        body.getChildren().add(rxRows);
        Label note = new Label(languageManager.getString("training4.rx.note"));
        note.getStyleClass().add("v2-muted");
        note.setWrapText(true);
        body.getChildren().add(note);

        Button start = new Button(languageManager.getString("training4.start"));
        start.getStyleClass().addAll("modern-button", "button-primary");
        start.setOnAction(e -> onScheduleOpen.accept(row.workout()));
        Button edit = new Button(languageManager.getString("plan.schedule.edit"));
        edit.getStyleClass().addAll("modern-button", "button-secondary");
        edit.setOnAction(e -> onScheduleEdit.accept(row.workout()));
        Button delete = new Button(languageManager.getString("plan.schedule.delete"));
        delete.getStyleClass().addAll("modern-button", "button-danger");
        delete.setOnAction(e -> {
            onScheduleDelete.accept(row.workout());
            collapseScheduleDetail();
        });
        scheduleDetailPane.show(row.dateText(), row.focus(), body, start, edit, delete);
    }

    private Label rxCell(String text, int column) {
        Label label = new Label(text);
        label.getStyleClass().add("rx-cell");
        label.setWrapText(true);
        HBox.setHgrow(label, Priority.ALWAYS);
        label.setMaxWidth(Double.MAX_VALUE);
        label.setMinWidth(column == 0 ? 150 : 72);
        return label;
    }


    /**
     * 刷新训练日程（生产入口）：直接用稳定日程对象，保留 UUID/revision，
     * 同日多条日程各自成行，启动时传入用户实际选中的那一条。
     */
    public void setScheduledWorkouts(List<PlannedWorkoutStore.ScheduledWorkout> workouts) {
        scheduleWorkouts = workouts == null ? List.of() : List.copyOf(workouts);
        rebuildScheduleRows();
    }

    /** 兼容旧调用/测试：把无 UUID 的旧日程转成只用于展示的稳定行；生产不得用这条路径启动训练。 */
    public void setSchedule(List<PlannedWorkoutStore.PlannedWorkout> workouts) {
        List<PlannedWorkoutStore.ScheduledWorkout> converted = new java.util.ArrayList<>();
        int index = 0;
        if (workouts != null) {
            for (PlannedWorkoutStore.PlannedWorkout workout : workouts) {
                if (workout == null) {
                    continue;
                }
                converted.add(new PlannedWorkoutStore.ScheduledWorkout(
                        "legacy:" + workout.date() + ":" + (++index), "legacy", workout.date(),
                        workout.name(), workout.focus(), null, null, "PLANNED", 1,
                        workout.exercises() == null ? List.of() : workout.exercises()));
            }
        }
        setScheduledWorkouts(converted);
    }

    private void rebuildScheduleRows() {
        scheduleData.clear();
        Locale locale = languageManager.getCurrentLanguage().getLocale();
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("MM-dd EEE", locale);
        for (PlannedWorkoutStore.ScheduledWorkout workout : scheduleWorkouts) {
            List<PlannedWorkoutStore.PlannedExercise> exercises = scheduleExercises(workout);
            int actionCount = exercises.size();
            int totalSets = 0;
            for (PlannedWorkoutStore.PlannedExercise exercise : exercises) {
                totalSets += Math.max(0, exercise.sets());
            }
            String summary = java.text.MessageFormat.format(
                    languageManager.getString("training4.schedule.summary"), actionCount, totalSets);
            scheduleData.add(new ScheduleRow(workout, workout.date(),
                    workout.name() == null ? "" : workout.name(),
                    workout.date().format(formatter),
                    localizedFocus(workout.focus()), summary));
        }
        // 日程没有名字时整列隐藏，避免一大片空白列
        boolean anyName = scheduleData.stream()
                .anyMatch(row -> row.name() != null && !row.name().isBlank());
        scheduleNameCol.setVisible(anyName);
        updateScheduleEmptyState();
        renderWeek();
        if (scheduleCaption != null) {
            scheduleCaption.setText(java.text.MessageFormat.format(
                    languageManager.getString("training4.schedule.count"), scheduleData.size()));
        }
        scheduleLoading = false;
        scheduleError = null;
        if (scheduleViewBuilt) {
            updateScheduleEmptyState();
            selectDefaultSchedule();
        }
    }

    /** 日程动作清单：优先旧表镜像；只有 prescription_json 的日程从完整处方回退展示。 */
    private static List<PlannedWorkoutStore.PlannedExercise> scheduleExercises(
            PlannedWorkoutStore.ScheduledWorkout workout) {
        if (workout == null) {
            return List.of();
        }
        if (workout.exercises() != null && !workout.exercises().isEmpty()) {
            return workout.exercises();
        }
        if (workout.prescriptionJson() == null || workout.prescriptionJson().isBlank()) {
            return List.of();
        }
        try {
            application.planning.PlanSnapshotCodec.WorkoutPrescription prescription =
                    application.planning.PlanSnapshotCodec.decodeWorkout(workout.prescriptionJson());
            List<PlannedWorkoutStore.PlannedExercise> result = new java.util.ArrayList<>();
            for (application.planning.PlanSnapshotCodec.ExercisePrescription exercise
                    : prescription.exercises()) {
                int sets = exercise.plannedSets().size();
                Integer reps = null;
                Double weight = null;
                for (application.planning.PlanSnapshotCodec.SetPrescription set
                        : exercise.plannedSets()) {
                    if (reps == null && set.reps() != null && set.reps() > 0) {
                        reps = set.reps();
                    }
                    if (weight == null && set.weightKg() != null && set.weightKg() > 0) {
                        weight = set.weightKg();
                    }
                }
                result.add(new PlannedWorkoutStore.PlannedExercise(exercise.name(), sets,
                        reps == null ? 0 : reps, 0, weight == null ? 0 : weight));
            }
            return result;
        } catch (RuntimeException broken) {
            return List.of();
        }
    }

    /** 3.2.2：优先选中今日安排，其次第一条；选中后详情立即可用。 */
    private void selectDefaultSchedule() {
        if (scheduleData.isEmpty()) {
            updateScheduleEmptyState();
            return;
        }
        ScheduleRow target = null;
        java.time.LocalDate today = java.time.LocalDate.now();
        for (ScheduleRow row : scheduleData) {
            if (today.equals(row.date())) {
                target = row;
                break;
            }
        }
        if (target == null) {
            target = scheduleData.get(0);
        }
        final ScheduleRow chosen = target;
        scheduleTable.getSelectionModel().select(chosen);
        scheduleTable.scrollTo(chosen);
        // 选中监听在真实场景已展示详情；若尚未注册监听，显式补一次
        if (scheduleSplit.getItems().contains(scheduleDetailPane)) {
            showScheduleDetail(chosen);
        }
    }

    /** 加载中：详情区与计数都明确进入加载态，不残留上一批日程。 */
    public void setScheduleLoading(boolean loading) {
        scheduleLoading = loading;
        if (loading) {
            scheduleError = null;
            scheduleCaption.setText(languageManager.getString("training4.schedule.loading"));
            scheduleCaption.setVisible(true);
            scheduleCaption.setManaged(true);
        }
        updateScheduleEmptyState();
        if (loading) {
            ensureScheduleDetail();
            scheduleDetailPane.showEmpty("training4.schedule.loading.title", "training4.schedule.loading.hint");
        }
    }

    /** 加载失败：保留错误信息供用户判断，不把失败伪装成“没有日程”。 */
    public void setScheduleError(String detail) {
        scheduleLoading = false;
        scheduleError = detail == null || detail.isBlank()
                ? languageManager.getString("training4.schedule.error.hint")
                : detail;
        updateScheduleEmptyState();
        ensureScheduleDetail();
        scheduleDetailPane.showEmpty("training4.schedule.error.title", "training4.schedule.error.hint");
    }

    /** 空/加载/错误/未选择/选中：五种状态互斥，优先展示真实状态。 */
    private void updateScheduleEmptyState() {
        boolean empty = scheduleData.isEmpty();
        boolean loading = scheduleLoading;
        boolean error = scheduleError != null;
        if (scheduleCaption != null) {
            scheduleCaption.setVisible(!loading && !error);
            scheduleCaption.setManaged(!loading && !error);
        }
        scheduleTable.setPlaceholder(new Label(loading
                ? languageManager.getString("training4.schedule.loading.title")
                : error ? languageManager.getString("training4.schedule.error.title")
                : languageManager.getString("table.empty.placeholder")));
        boolean showList = !empty && !loading && !error;
        scheduleTable.setVisible(showList);
        scheduleTable.setManaged(showList);
        boolean showEmpty = empty || loading || error;
        scheduleEmpty.setVisible(showEmpty);
        scheduleEmpty.setManaged(showEmpty);
        if (showEmpty) {
            if (loading) {
                scheduleEmpty.setTitle(languageManager.getString("training4.schedule.loading.title"));
                scheduleEmpty.setDescription(languageManager.getString("training4.schedule.loading.hint"));
            } else if (error) {
                scheduleEmpty.setTitle(languageManager.getString("training4.schedule.error.title"));
                scheduleEmpty.setDescription(scheduleError);
            } else {
                scheduleEmpty.setTitle(languageManager.getString("plan.schedule.empty.title"));
                scheduleEmpty.setDescription(languageManager.getString("plan.schedule.empty.hint"));
            }
            scheduleSplit.getItems().remove(scheduleDetailPane);
        } else if (scheduleViewBuilt && !scheduleSplit.getItems().contains(scheduleDetailPane)) {
            ensureScheduleDetail();
        }
        btnEditSchedule.setDisable(empty || loading || error);
        if (!showEmpty && scheduleTable.getSelectionModel().getSelectedItem() == null) {
            ensureScheduleDetail();
            scheduleDetailPane.showEmpty("training4.schedule.unselected.title",
                    "training4.schedule.unselected.hint");
        }
    }

    private String localizedFocus(String focus) {
        if (focus == null || focus.isBlank()) {
            return "";
        }
        String key = "plan.generator.focus." + focus.toLowerCase(Locale.ROOT);
        String value = languageManager.getString(key);
        return value == null || value.equals(key) ? focus : value;
    }

    /** 表格数据（宿主负责填充）。 */
    public ObservableList<TrainingPlanRow> getItems() {
        return data;
    }

    /** 语言切换后刷新列名、按钮、标签和空表提示。 */
    public void updateTexts() {
        tableLabel.setText(languageManager.getString("table.label.training.plans"));
        tipLabel.setText(languageManager.getString("table.tip.training.plans"));
        nameCol.setText(languageManager.getString("table.column.plan.name"));
        exerciseCountCol.setText(languageManager.getString("table.column.exercise.count"));
        sessionCountCol.setText(languageManager.getString("table.column.session.count"));
        btnViewDetails.setText(languageManager.getString("btn.free.create"));
        btnCreateFromTemplate.setText(languageManager.getString("btn.create.from.template"));
        btnDeletePlan.setText(languageManager.getString("btn.delete.plan"));
        menuMore.setText(languageManager.getString("button.more"));
        menuDeletePlan.setText(languageManager.getString("btn.delete.plan"));
        menuRefresh.setText(languageManager.getString("btn.refresh.data"));
        btnGeneratePlan.setText(languageManager.getString("button.plan.generator"));
        menuWeeklyPlan.setText(languageManager.getString("button.weekly.view"));
        btnManageExercises.setText(languageManager.getString("btn.manage.exercises"));
        btnCalendar.setText(languageManager.getString("button.calendar"));
        btnCyclePlan.setText(languageManager.getString("btn.cycle.plan"));
        scheduleEmpty.setTitle(languageManager.getString("plan.schedule.empty.title"));
        scheduleEmpty.setDescription(languageManager.getString("plan.schedule.empty.hint"));
        btnEmptyGenerate.setText(languageManager.getString("plan.schedule.empty.action"));
        scheduleLabel.setText(languageManager.getString("plan.schedule.title"));
        exNameCol.setText(languageManager.getString("training3.plan.exercise"));
        exGroupCol.setText(languageManager.getString("training3.plan.group"));
        exPlanCol.setText(languageManager.getString("training3.plan.arrangement"));
        scheduleNameCol.setText(languageManager.getString("plan.schedule.name"));
        btnEditSchedule.setText(languageManager.getString("plan.schedule.edit"));
        btnDeleteSchedule.setText(languageManager.getString("plan.schedule.delete"));
        menuDeleteSchedule.setText(languageManager.getString("plan.schedule.delete"));
        scheduleDateCol.setText(languageManager.getString("plan.schedule.date"));
        scheduleFocusCol.setText(languageManager.getString("training4.schedule.category"));
        scheduleExercisesCol.setText(languageManager.getString("training4.schedule.summary.label"));
        Label placeholder = new Label(languageManager.getString("table.empty.placeholder"));
        placeholder.getStyleClass().add("label-subtitle");
        table.setPlaceholder(placeholder);
    }

    /** 过期日程整行变淡，今天及以后保持正常。 */
    private void applyPastStyle(TableRow<ScheduleRow> row, ScheduleRow item) {
        row.getStyleClass().remove("table-row-past");
        if (item != null && item.date() != null && item.date().isBefore(LocalDate.now())) {
            row.getStyleClass().add("table-row-past");
        }
    }
}
