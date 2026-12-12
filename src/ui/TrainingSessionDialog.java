package ui;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.cell.PropertyValueFactory;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import model.Exercise;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import util.LanguageManager;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 训练记录添加/编辑对话框（从 MainView 抽出的独立组件）。
 *
 * <p>只负责“界面 + 输入校验 + 收集结果”，不直接操作数据库或内存计划：
 * 返回 {@link Result}（日期 + 训练记录列表），由宿主 MainView 负责带事务的持久化和内存回滚。
 * 添加模式与编辑模式共用同一套动作/组编辑面板，避免两份近 200 行的重复代码。
 */
public final class TrainingSessionDialog {

    /** 对话框结果：用户选择的日期与构造好的训练记录。 */
    public record Result(LocalDate date, String title, List<TrainingRecord> records) {
    }

    private final Scene ownerScene;
    private final TrainingPlan plan;
    private final TrainingSession existingSession;
    private final List<TrainingRecord> prefillRecords;
    private final AlertSink alertSink;
    private final boolean planMode;
    private final boolean editPlan;
    private final LanguageManager languageManager = LanguageManager.getInstance();

    private final ObservableList<ExerciseRecordData> exerciseRecords = FXCollections.observableArrayList();
    private final VBox exerciseContainer = new VBox(15);
    private DatePicker datePicker;

    private TrainingSessionDialog(Scene ownerScene, TrainingPlan plan,
                                  TrainingSession existingSession, List<TrainingRecord> prefillRecords,
                                  AlertSink alertSink, boolean planMode) {
        this(ownerScene, plan, existingSession, prefillRecords, alertSink, planMode, false);
    }

    private TrainingSessionDialog(Scene ownerScene, TrainingPlan plan,
                                  TrainingSession existingSession, List<TrainingRecord> prefillRecords,
                                  AlertSink alertSink, boolean planMode, boolean editPlan) {
        this.ownerScene = ownerScene;
        this.plan = plan;
        this.existingSession = existingSession;
        this.prefillRecords = prefillRecords;
        this.alertSink = alertSink;
        this.planMode = planMode;
        this.editPlan = editPlan;
    }

    /**
     * 打开添加/编辑训练记录对话框。
     *
     * @param ownerScene 主场景（用于样式/owner）
     * @param plan 当前训练计划（提供动作库）
     * @param existingSession 编辑时传入原会话；添加时传 null
     * @param alertSink 弹窗回调（校验失败提示）
     * @return 用户确认后的结果；取消时为空
     */
    public static Optional<Result> show(Scene ownerScene, TrainingPlan plan,
                                        TrainingSession existingSession, AlertSink alertSink) {
        service.ExerciseCatalog.ensureSeeded(plan);
        return new TrainingSessionDialog(ownerScene, plan, existingSession, null, alertSink, false).showDialog();
    }

    /**
     * 以“添加”模式打开对话框，并用给定记录预填（用于重复上次训练）。
     *
     * @param prefillRecords 预填的动作/组数据（深拷贝为界面输入行，不会影响原会话）
     */
    public static Optional<Result> showWithPrefill(Scene ownerScene, TrainingPlan plan,
                                                   List<TrainingRecord> prefillRecords, AlertSink alertSink) {
        service.ExerciseCatalog.ensureSeeded(plan);
        return new TrainingSessionDialog(ownerScene, plan, null, prefillRecords, alertSink, false).showDialog();
    }

    /** 用与“添加训练记录”完全相同的窗口创建计划；标题作为计划名称。 */
    public static Optional<Result> showForPlan(Scene ownerScene, TrainingPlan plan, AlertSink alertSink) {
        service.ExerciseCatalog.ensureSeeded(plan);
        return new TrainingSessionDialog(ownerScene, plan, null, null, alertSink, true).showDialog();
    }

    /** 编辑已有计划的动作和默认组数据。 */
    public static Optional<Result> showForPlanEdit(Scene ownerScene, TrainingPlan planToEdit, AlertSink alertSink) {
        // 编辑已有计划时不能注入整套动作库，否则会把未加入计划的动作带进编辑器
        List<TrainingRecord> prefill = new ArrayList<>();
        for (Exercise exercise : planToEdit.getExercises()) {
            prefill.add(TrainingRecord.forPlanning(exercise,
                    planToEdit.getPlannedSets(exercise.getName())));
        }
        return new TrainingSessionDialog(ownerScene, planToEdit, null, prefill, alertSink, true, true)
                .showDialog();
    }

    private Optional<Result> showDialog() {
        boolean editing = existingSession != null;
        Dialog<Result> dialog = new Dialog<>();
        if (planMode) {
            dialog.setTitle(languageManager.getString(editPlan
                    ? "dialog.free.plan.edit.title" : "dialog.free.plan.title"));
            dialog.setHeaderText(languageManager.getString(editPlan
                    ? "dialog.free.plan.edit.header" : "dialog.free.plan.header"));
        } else {
            dialog.setTitle(languageManager.getString(editing ? "dialog.edit.training.title" : "dialog.add.training.title"));
            dialog.setHeaderText(languageManager.getString(editing ? "dialog.edit.training.header" : "dialog.add.training.header"));
        }
        StyleSupport.applyDialogStyles(dialog, ownerScene);
        dialog.setOnShown(event -> StyleSupport.asRightDrawer(dialog, ownerScene));

        VBox mainContainer = new VBox(15);
        mainContainer.setPadding(new Insets(20));
        mainContainer.setPrefWidth(980);
        mainContainer.setPrefHeight(600);

        // 标题与日期
        TextField titleField = new TextField(editing ? existingSession.getTitle()
                : editPlan ? plan.getName() : "");
        titleField.setPromptText(languageManager.getString(planMode
                ? "dialog.free.plan.name.prompt" : "label.training.title.prompt"));
        HBox titleBox = new HBox(10,
                new Label(languageManager.getString(planMode
                        ? "dialog.free.plan.name" : "label.training.title")), titleField);
        titleBox.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(titleField, javafx.scene.layout.Priority.ALWAYS);

        HBox dateBox = new HBox(10);
        dateBox.setAlignment(Pos.CENTER_LEFT);
        datePicker = new DatePicker(editing ? existingSession.getDate() : LocalDate.now());
        dateBox.getChildren().addAll(new Label(languageManager.getString("label.training.date")), datePicker);

        // 动作记录列表
        ScrollPane scrollPane = new ScrollPane();
        scrollPane.setFitToWidth(true);
        scrollPane.setPrefHeight(450);
        exerciseContainer.setPadding(new Insets(10));
        scrollPane.setContent(exerciseContainer);

        // 编辑模式：从现有会话预填；添加模式：可传入预填记录（重复上次训练）
        if (editing) {
            prefillFromRecords(existingSession.getRecords());
        } else if (prefillRecords != null) {
            prefillFromRecords(prefillRecords);
        }

        // 为已加载记录创建面板
        for (ExerciseRecordData exerciseRecord : exerciseRecords) {
            buildExercisePanel(exerciseRecord);
        }

        // 添加动作按钮
        Button btnAddExercise = new Button(languageManager.getString("button.add.exercise"));
        btnAddExercise.getStyleClass().addAll("modern-button", "button-default");
        btnAddExercise.setOnAction(e -> chooseExercise().ifPresent(exercise -> {
            ExerciseRecordData newRecord = new ExerciseRecordData(exercise, 0.0);
            exerciseRecords.add(newRecord);
            buildExercisePanel(newRecord);
        }));

        // 添加模式：自动带出第一个动作
        mainContainer.getChildren().addAll(titleBox, dateBox,
                new Label(languageManager.getString("label.training.exercises")), scrollPane, btnAddExercise);
        dialog.getDialogPane().setContent(mainContainer);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);

        String emptyListMessageKey = editing ? "message.at.least.keep.one.exercise" : "message.add.at.least.one.exercise";
        // 输入不合法时拦截 OK，保持对话框打开、不丢失用户输入
        javafx.scene.Node okButton = dialog.getDialogPane().lookupButton(ButtonType.OK);
        if (okButton != null) {
            okButton.addEventFilter(javafx.event.ActionEvent.ACTION, event -> {
                if (!validate(emptyListMessageKey)) {
                    event.consume();
                }
            });
        }

        dialog.setResultConverter(button -> {
            if (button != ButtonType.OK || !validate(emptyListMessageKey)) {
                return null;
            }
            List<TrainingRecord> records = new ArrayList<>();
            for (ExerciseRecordData exerciseRecord : exerciseRecords) {
                List<TrainingSet> sets = new ArrayList<>();
                for (SetInputRow row : exerciseRecord.getSets()) {
                    if (planMode && row.getReps() <= 0) {
                        continue;
                    }
                    TrainingSet set = new TrainingSet(util.Units.weightToStorage(row.getWeight()), row.getReps());
                    set.setWarmup(row.isWarmup());
                    if (row.getRpe() > 0) {
                        set.setRpe(row.getRpe());
                    }
                    if (row.getRir() > 0) {
                        set.setRir(row.getRir());
                    }
                    set.setRestSeconds(row.getRestSeconds());
                    set.setFailed(!row.isCompleted());
                    preserveSetEvidence(set, row);
                    sets.add(set);
                }
                TrainingRecord record = new TrainingRecord(exerciseRecord.getExercise(),
                        sets, exerciseRecord.getRpe(), 0.0);
                record.setUuid(exerciseRecord.getSourceRecordUuid());
                for (TrainingSet set : sets) {
                    if (set.getRestSeconds() > 0) {
                        record.setRestSeconds(set.getRestSeconds());
                        break;
                    }
                }
                records.add(record);
            }
            return new Result(datePicker.getValue(), titleField.getText(), records);
        });

        return dialog.showAndWait();
    }

    /** 打开动作库选择动作；也支持新建自定义动作。 */
    private Optional<Exercise> chooseExercise() {
        return ExercisePickerDialog.showSingle(ownerScene, plan, alertSink);
    }

    /** 把训练记录转换为界面输入行。 */
    private void prefillFromRecords(List<TrainingRecord> records) {
        for (TrainingRecord record : records) {
            ExerciseRecordData exerciseRecord = new ExerciseRecordData(record.getExercise(), record.getRpe());
            // 记录身份随编辑行带回，保存时保留同一 uuid，避免编辑等于删除重建。
            exerciseRecord.setSourceRecordUuid(record.getUuid());
            for (TrainingSet set : record.getSets()) {
                SetInputRow row = new SetInputRow(
                        util.Units.weightToDisplay(set.getWeight()), set.getReps());
                row.setSourceSet(set);
                row.setWarmup(set.isWarmup());
                row.setRpe(set.getRpe() == null ? 0 : set.getRpe());
                row.setRir(set.getRir() == null ? 0 : set.getRir());
                row.setRestSeconds(set.getRestSeconds() > 0 ? set.getRestSeconds() : record.getRestSeconds());
                row.setCompleted(!set.isFailed());
                exerciseRecord.getSets().add(row);
            }
            exerciseRecords.add(exerciseRecord);
        }
    }

    /**
     * 构建单个动作的编辑面板（动作、RPE、组表格、增删按钮）。
     */
    private void buildExercisePanel(ExerciseRecordData exerciseRecord) {
        VBox exercisePanel = new VBox(10);
        exercisePanel.setPadding(new Insets(15));
        exercisePanel.getStyleClass().add("panel");

        // 动作选择器与 RPE
        HBox headerBox = new HBox(8);
        headerBox.setAlignment(Pos.CENTER_LEFT);
        Button exerciseButton = new Button();
        exerciseButton.getStyleClass().add("exercise-picker-button");
        exerciseButton.setPrefWidth(240);
        exerciseButton.setMinWidth(210);
        java.util.function.Consumer<Exercise> updateButton = exercise ->
                exerciseButton.setText(exercise == null
                        ? languageManager.getString("button.choose.exercise")
                        : util.ExerciseDisplay.name(exercise));
        updateButton.accept(exerciseRecord.getExercise());
        exerciseButton.setOnAction(e -> ExercisePickerDialog.showSingle(ownerScene, plan, alertSink)
                .ifPresent(exercise -> {
                    exerciseRecord.setExercise(exercise);
                    updateButton.accept(exercise);
                }));

        TextField rpeField = new TextField(service.RpeRules.formatOptional(exerciseRecord.getRpe()));
        rpeField.setPromptText(languageManager.getString("label.rpe.optional"));
        rpeField.setPrefWidth(65);
        rpeField.getStyleClass().add("dialog-text-field");
        rpeField.textProperty().addListener((obs, oldVal, newVal) ->
                // M1-07：空白/非法即未记录（0 哨兵），不再保留旧值冒充本次输入
                exerciseRecord.setRpe(service.RpeRules.parseSessionOrUnrecorded(newVal)));
        Label rpeLabel = new Label(languageManager.getString("label.rpe"));
        rpeLabel.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        Button btnGuide = new Button(languageManager.getString("button.exercise.guide"));
        btnGuide.getStyleClass().addAll("modern-button", "button-purple");
        btnGuide.setMinWidth(120);
        btnGuide.setPrefWidth(120);
        btnGuide.setMaxWidth(120);
        btnGuide.setFocusTraversable(false);
        btnGuide.setOnAction(e -> ExerciseGuideDialog.show(ownerScene, exerciseRecord.getExercise()));
        Label toggleDetails = new Label("▴");
        toggleDetails.getStyleClass().add("exercise-region-toggle");
        toggleDetails.setMinSize(12, 12);
        toggleDetails.setPrefSize(12, 12);
        toggleDetails.setMaxSize(12, 12);
        toggleDetails.setCursor(javafx.scene.Cursor.HAND);
        Label exerciseLabel = new Label(languageManager.getString("label.exercise"));
        exerciseLabel.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        javafx.scene.layout.Region headerSpacer = new javafx.scene.layout.Region();
        HBox.setHgrow(headerSpacer, javafx.scene.layout.Priority.ALWAYS);
        headerBox.getChildren().addAll(exerciseLabel, exerciseButton,
                btnGuide, rpeLabel, rpeField, headerSpacer, toggleDetails);

        // 组表格
        TableView<SetInputRow> setsTable = new TableView<>();
        setsTable.setItems(exerciseRecord.getSets());
        setsTable.setPrefHeight(150);
        setsTable.setEditable(true);
        setsTable.setPlaceholder(new Label(languageManager.getString("table.empty.placeholder")));
        setsTable.getStyleClass().add("table-view");

        TableColumn<SetInputRow, String> setNumberCol = new TableColumn<>(
                languageManager.getString("label.set.number"));
        setNumberCol.setCellValueFactory(param -> new javafx.beans.property.SimpleStringProperty(""));
        setNumberCol.setCellFactory(column -> new javafx.scene.control.TableCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty ? null : String.valueOf(getIndex() + 1));
            }
        });
        setNumberCol.setPrefWidth(70);
        setNumberCol.setSortable(false);

        TableColumn<SetInputRow, Boolean> completedCol = new TableColumn<>(
                languageManager.getString("label.set.completed"));
        completedCol.setCellValueFactory(new PropertyValueFactory<>("completed"));
        completedCol.setCellFactory(javafx.scene.control.cell.CheckBoxTableCell.forTableColumn(completedCol));
        completedCol.setPrefWidth(110);
        completedCol.setEditable(true);

        TableColumn<SetInputRow, Double> weightCol = new TableColumn<>(
                languageManager.getString("label.weight").replace(":", "")
                        + " (" + util.Units.weightUnit() + ")");
        weightCol.setCellValueFactory(new PropertyValueFactory<>("weight"));
        weightCol.setCellFactory(column -> new SetDoubleEditingCell());
        weightCol.setPrefWidth(120);
        weightCol.setEditable(true);
        weightCol.setOnEditCommit(e -> e.getTableView().getItems()
                .get(e.getTablePosition().getRow()).setWeight(e.getNewValue()));

        TableColumn<SetInputRow, Integer> repsCol = new TableColumn<>(
                languageManager.getString("label.reps").replace(":", ""));
        repsCol.setCellValueFactory(new PropertyValueFactory<>("reps"));
        repsCol.setCellFactory(column -> new SetIntegerEditingCell());
        repsCol.setPrefWidth(100);
        repsCol.setEditable(true);
        repsCol.setOnEditCommit(e -> e.getTableView().getItems()
                .get(e.getTablePosition().getRow()).setReps(e.getNewValue()));

        TableColumn<SetInputRow, Boolean> warmupCol = new TableColumn<>(
                languageManager.getString("label.set.warmup"));
        warmupCol.setCellValueFactory(new PropertyValueFactory<>("warmup"));
        warmupCol.setCellFactory(javafx.scene.control.cell.CheckBoxTableCell.forTableColumn(warmupCol));
        warmupCol.setPrefWidth(70);
        warmupCol.setEditable(true);

        TableColumn<SetInputRow, Double> rpeCol = new TableColumn<>(
                languageManager.getString("label.set.rpe"));
        rpeCol.setCellValueFactory(new PropertyValueFactory<>("rpe"));
        rpeCol.setCellFactory(column -> new SetDoubleEditingCell());
        rpeCol.setPrefWidth(70);
        rpeCol.setEditable(true);
        rpeCol.setOnEditCommit(e -> e.getTableView().getItems()
                .get(e.getTablePosition().getRow()).setRpe(e.getNewValue() == null ? 0 : e.getNewValue()));

        TableColumn<SetInputRow, Double> rirCol = new TableColumn<>(
                languageManager.getString("label.set.rir"));
        rirCol.setCellValueFactory(new PropertyValueFactory<>("rir"));
        rirCol.setCellFactory(column -> new SetDoubleEditingCell());
        rirCol.setPrefWidth(70);
        rirCol.setEditable(true);
        rirCol.setOnEditCommit(e -> e.getTableView().getItems()
                .get(e.getTablePosition().getRow()).setRir(e.getNewValue() == null ? 0 : e.getNewValue()));

        TableColumn<SetInputRow, Integer> restCol = new TableColumn<>(
                languageManager.getString("label.set.rest"));
        restCol.setCellValueFactory(new PropertyValueFactory<>("restSeconds"));
        restCol.setCellFactory(column -> new SetIntegerEditingCell());
        restCol.setPrefWidth(80);
        restCol.setEditable(true);
        restCol.setOnEditCommit(e -> e.getTableView().getItems()
                .get(e.getTablePosition().getRow()).setRestSeconds(e.getNewValue() == null ? 0 : e.getNewValue()));

        setsTable.getColumns().addAll(setNumberCol, warmupCol, weightCol, repsCol, rpeCol, rirCol, restCol, completedCol);

        // 增删组 + 删除动作
        HBox buttonBox = new HBox(10);
        Button btnAddSet = new Button(languageManager.getString("button.add.set"));
        btnAddSet.getStyleClass().addAll("modern-button", "button-dark");
        btnAddSet.setOnAction(e -> exerciseRecord.getSets().add(new SetInputRow(0, 0)));
        Button btnDeleteSet = new Button(languageManager.getString("button.delete.set"));
        btnDeleteSet.getStyleClass().addAll("modern-button", "button-danger");
        btnDeleteSet.setOnAction(e -> {
            SetInputRow selected = setsTable.getSelectionModel().getSelectedItem();
            if (selected != null) {
                exerciseRecord.getSets().remove(selected);
            }
        });
        buttonBox.getChildren().addAll(btnAddSet, btnDeleteSet);

        Button btnDeleteExercise = new Button(languageManager.getString("button.delete") + " "
                + languageManager.getString("label.exercise").replace(":", ""));
        btnDeleteExercise.getStyleClass().addAll("modern-button", "button-danger");
        btnDeleteExercise.setOnAction(e -> {
            exerciseRecords.remove(exerciseRecord);
            exerciseContainer.getChildren().remove(exercisePanel);
        });

        HBox bottomBox = new HBox(10);
        bottomBox.setAlignment(Pos.CENTER_RIGHT);
        bottomBox.getChildren().addAll(buttonBox, btnDeleteExercise);

        VBox details = new VBox(8, setsTable, bottomBox);
        toggleDetails.setOnMouseClicked(e -> {
            boolean show = !details.isVisible();
            details.setVisible(show);
            details.setManaged(show);
            toggleDetails.setText(show ? "▴" : "▾");
        });

        exercisePanel.getChildren().addAll(headerBox, details);
        exerciseContainer.getChildren().add(exercisePanel);
    }

    /**
     * 编辑已有组时保留组级稳定证据：uuid/clientId/revision 始终沿用原组；
     * 完成状态未被用户改动时，state 与 completedAt 也原样保留（改状态则按新输入记录）。
     */
    private static void preserveSetEvidence(TrainingSet set, SetInputRow row) {
        TrainingSet source = row.getSourceSet();
        if (source == null) {
            return;
        }
        set.setUuid(source.getUuid());
        set.setClientId(source.getClientId());
        set.setRevision(source.getRevision());
        boolean sourceCompleted = TrainingSet.STATE_COMPLETED.equals(source.getState());
        if (sourceCompleted == row.isCompleted()) {
            set.setState(source.getState());
            if (row.isCompleted()) {
                set.setCompletedAt(source.getCompletedAt());
            }
        }
    }

    /**
     * 校验输入；不合法时弹窗并返回 false。
     */
    private boolean validate(String emptyListMessageKey) {
        LocalDate date = datePicker.getValue();
        if (date == null) {
            alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.select.date");
            return false;
        }
        if (exerciseRecords.isEmpty()) {
            alertSink.show(Alert.AlertType.ERROR, "alert.title.error", emptyListMessageKey);
            return false;
        }
        for (ExerciseRecordData exerciseRecord : exerciseRecords) {
            if (exerciseRecord.getExercise() == null) {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.select.all.exercises");
                return false;
            }
            if (planMode) {
                continue;
            }
            if (exerciseRecord.getSets().isEmpty()) {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.exercise.need.one.set",
                        util.ExerciseDisplay.name(exerciseRecord.getExercise()));
                return false;
            }
            for (SetInputRow setRow : exerciseRecord.getSets()) {
                if (setRow.getReps() <= 0) {
                    alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                            "message.reps.must.greater.than.zero", util.ExerciseDisplay.name(exerciseRecord.getExercise()));
                    return false;
                }
                if (setRow.getWeight() < 0) {
                    alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                            "message.weight.must.not.negative", util.ExerciseDisplay.name(exerciseRecord.getExercise()));
                    return false;
                }
            }
        }
        return true;
    }
}
