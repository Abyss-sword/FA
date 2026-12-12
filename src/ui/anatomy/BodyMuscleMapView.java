package ui.anatomy;

import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.beans.property.SimpleObjectProperty;
import javafx.geometry.Bounds;
import javafx.geometry.Insets;
import javafx.geometry.Point2D;
import javafx.geometry.Pos;
import javafx.scene.AccessibleRole;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TitledPane;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.SVGPath;
import javafx.util.Duration;
import ui.design.ThemeTokens;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * 可交互人体肌群图（M3 SVG 人体肌群图）：正视 + 背视 + 辅助区域。
 *
 * <p><b>职责边界</b>：本视图只负责结构与状态样式类，不写死任何颜色：
 * 每个肌群节点始终带 {@code body-map-muscle}，再按数据附加
 * {@code body-map-level-0..4}、{@code body-map-planned}、{@code body-map-planned-only}、
 * {@code body-map-recent}、{@code body-map-target}、{@code body-map-selected}；
 * 具体填充/描边/斜线/焦点环由 {@code styles_components.css} 中的同名单/复合选择器提供。
 *
 * <p><b>数据状态语义</b>：颜色只表达记录到的训练组数量级；无数据/0 组显示灰色；
 * 只有计划组时按“计划中（未完成）”处理，不产生完成训练量；近期训练、动作目标都是独立标记，
 * 颜色不是医学恢复结论。图例、数据来源与免责声明来自 {@link BodyMapModel}。
 *
 * <p><b>交互与无障碍</b>：
 * <ul>
 *   <li>鼠标悬停显示 tooltip；点击（主键）触发 {@link #setOnMuscleSelected(Consumer)} 回调；</li>
 *   <li>每个肌群节点可聚焦（Tab 顺序按正视 → 背视 → 辅助区域），方向键在节点间移动，
 *       Enter/Space 触发选择，Home/End 跳到首/末，Esc 清除选中；</li>
 *   <li>焦点/悬停会在下方“当前肌群”标签中显示同样的文字说明，避免只靠悬停可见；</li>
 *   <li>{@link #getTextSummary()} 与可展开的“文字列表（无障碍替代）”提供与图形等价的全量描述，
 *       所有节点的 {@code accessibleText} 也带同一份文字。</li>
 * </ul>
 *
 * <p><b>线程</b>：本类所有方法必须在 JavaFX 应用线程调用。
 */
public final class BodyMuscleMapView extends Pane {

    /** 视图根样式类。 */
    public static final String STYLE_CLASS = "body-map-view";

    /** 单个肌群节点样式类。 */
    public static final String MUSCLE_STYLE_CLASS = "body-map-muscle";

    /** 量级样式类前缀（0–4）。 */
    public static final String LEVEL_STYLE_PREFIX = "body-map-level-";

    /** 计划中（有任意计划组）标记样式类。 */
    public static final String PLANNED_STYLE_CLASS = "body-map-planned";

    /** 只有计划组、无完成组的强化样式类。 */
    public static final String PLANNED_ONLY_STYLE_CLASS = "body-map-planned-only";

    /** 近期训练标记样式类。 */
    public static final String RECENT_STYLE_CLASS = "body-map-recent";

    /** 动作目标标记样式类。 */
    public static final String TARGET_STYLE_CLASS = "body-map-target";

    /** 选中状态样式类。 */
    public static final String SELECTED_STYLE_CLASS = "body-map-selected";

    /** 全部需要随数据刷新的状态样式类（不含基础类与选中类）。 */
    private static final List<String> STATE_STYLE_CLASSES = List.of(
            "body-map-level-0", "body-map-level-1", "body-map-level-2",
            "body-map-level-3", "body-map-level-4",
            PLANNED_STYLE_CLASS, PLANNED_ONLY_STYLE_CLASS, RECENT_STYLE_CLASS, TARGET_STYLE_CLASS);

    private final VBox content = new VBox(ThemeTokens.Spacing.MD);
    private final ObjectProperty<BodyMapModel> model = new SimpleObjectProperty<>(this, "model");
    private final ReadOnlyStringWrapper selectedMuscleId =
            new ReadOnlyStringWrapper(this, "selectedMuscleId", null);

    private final Map<BodyMuscle, SVGPath> muscleNodes = new EnumMap<>(BodyMuscle.class);
    private final Map<BodyMuscle, Tooltip> muscleTooltips = new EnumMap<>(BodyMuscle.class);
    private final Map<BodyMuscle, Label> auxLabels = new EnumMap<>(BodyMuscle.class);

    private final Label windowLabel = new Label();
    private final Label frontCaption = new Label();
    private final Label backCaption = new Label();
    private final Label auxCaption = new Label();
    private final Label detailLabel = new Label();
    private final Label legendTitle = new Label();
    private final FlowPane legendPane = new FlowPane(ThemeTokens.Spacing.SM, ThemeTokens.Spacing.XS);
    private final VBox legendBox = new VBox(ThemeTokens.Spacing.XS);
    private final Label dataSourceLabel = new Label();
    private final Label disclaimerLabel = new Label();
    private final HBox auxItems = new HBox(ThemeTokens.Spacing.SM);
    private final HBox auxRow = new HBox(ThemeTokens.Spacing.SM);
    private final TextArea textListArea = new TextArea();
    private final Label textListHint = new Label();
    private TitledPane textListPane;

    private BodyMapTexts texts;
    private Consumer<String> onMuscleSelected;

    /** 空数据视图：全部肌群灰色，仍显示图例、数据来源与免责声明。 */
    public BodyMuscleMapView() {
        this(null, BodyMapTexts.current());
    }

    /** 用给定模型构造视图。 */
    public BodyMuscleMapView(BodyMapModel model) {
        this(model, BodyMapTexts.current());
    }

    /** 用给定模型与文案构造视图（测试可传固定中文/英文文案）。 */
    public BodyMuscleMapView(BodyMapModel model, BodyMapTexts texts) {
        this.texts = texts == null ? BodyMapTexts.chinese() : texts;
        getStyleClass().add(STYLE_CLASS);
        setAccessibleRole(AccessibleRole.PARENT);
        setPadding(new Insets(ThemeTokens.Spacing.SM));
        setFocusTraversable(false);
        buildChrome();
        getChildren().add(content);
        this.model.addListener((observable, oldValue, newValue) -> renderModel());
        setModel(model);
    }

    // ---------------------------------------------------------------- 公共 API

    /** 当前视图模型；不会为 {@code null}（未设置时为空模型）。 */
    public BodyMapModel getModel() {
        return model.get();
    }

    /** 模型属性，便于调用方绑定或监听。 */
    public ObjectProperty<BodyMapModel> modelProperty() {
        return model;
    }

    /** 注入/替换模型；传 {@code null} 表示“无数据”（全灰）。 */
    public void setModel(BodyMapModel newModel) {
        BodyMapModel effective = newModel == null ? BodyMapData.emptyModel(texts) : newModel;
        if (effective == model.get()) {
            renderModel();
            return;
        }
        model.set(effective);
    }

    /** 肌群被点击/键盘选中时的回调，参数为 {@link BodyMuscle#id()} 稳定 id。 */
    public void setOnMuscleSelected(Consumer<String> handler) {
        this.onMuscleSelected = handler;
    }

    /** 当前选择回调（可能为 {@code null}）。 */
    public Consumer<String> getOnMuscleSelected() {
        return onMuscleSelected;
    }

    /** 当前选中肌群的稳定 id；未选中时为 {@code null}。 */
    public String getSelectedMuscleId() {
        return selectedMuscleId.get();
    }

    /** 当前选中肌群 id 的只读属性。 */
    public ReadOnlyStringProperty selectedMuscleIdProperty() {
        return selectedMuscleId.getReadOnlyProperty();
    }

    /** 以编程方式选中指定肌群；未知 id 忽略，不触发回调。 */
    public void setSelectedMuscleId(String muscleId) {
        if (muscleId == null || muscleId.isBlank()) {
            selectedMuscleId.set(null);
            applySelectionStyles();
            restoreDetail();
            return;
        }
        Optional<BodyMuscle> muscle = BodyMuscle.fromId(muscleId);
        if (muscle.isEmpty()) {
            return;
        }
        selectedMuscleId.set(muscle.get().id());
        applySelectionStyles();
        showDetail(muscle.get());
    }

    /** 清除选中状态（不触发回调）。 */
    public void clearSelection() {
        setSelectedMuscleId(null);
    }

    /**
     * 每个肌群一行的文字描述（顺序为 {@link BodyMuscle} 枚举顺序），
     * 末尾附数据来源与免责声明；无数据区域明确写“无数据”。
     *
     * <p>该字符串同时用于可展开的文字列表、视图 accessibleText 与无障碍读屏。</p>
     */
    public String getTextSummary() {
        BodyMapModel current = model.get();
        StringBuilder builder = new StringBuilder(texts.summaryHeader());
        if (!current.windowLabel().isBlank()) {
            builder.append(System.lineSeparator()).append(texts.windowPrefix()).append(current.windowLabel());
        }
        for (MuscleState state : current.states()) {
            builder.append(System.lineSeparator()).append(texts.describe(state));
        }
        String source = effectiveDataSourceNote();
        if (!source.isBlank()) {
            builder.append(System.lineSeparator()).append(source);
        }
        String notice = effectiveDisclaimer();
        if (!notice.isBlank()) {
            builder.append(System.lineSeparator()).append(notice);
        }
        return builder.toString();
    }

    /** 当前图例文案（供测试/无障碍读取，顺序与模型一致）。 */
    public List<String> getLegendTexts() {
        List<String> labels = new ArrayList<>();
        for (LegendEntry entry : model.get().legend()) {
            labels.add(retranslatedLabel(entry));
        }
        return List.copyOf(labels);
    }

    /** 有效免责声明文本（默认文案会跟随当前语言重译）。 */
    public String getDisclaimerText() {
        return effectiveDisclaimer();
    }

    /** 有效数据来源说明文本。 */
    public String getDataSourceText() {
        return effectiveDataSourceNote();
    }

    /** 当前数据时间窗文案（为空表示未指定）。 */
    public String getWindowLabelText() {
        return model.get().windowLabel();
    }

    /** 查找某肌群对应的可交互节点（测试与外部聚焦用）。 */
    public Optional<Node> findMuscleNode(String muscleId) {
        return BodyMuscle.fromId(muscleId).map(muscleNodes::get);
    }

    /**
     * 肌群节点的 Tab/方向键浏览顺序（正视 → 背视 → 辅助区域），返回稳定 id。
     *
     * <p>节点创建顺序与场景图顺序一致，默认 JavaFX 焦点遍历按该顺序行走；
     * 方向键则在该顺序之外还做屏幕位置就近选择（见 {@code moveFocus}）。
     */
    public List<String> getFocusOrder() {
        List<String> order = new ArrayList<>(BodyMuscle.values().length);
        for (BodyMuscle.BodyView view : List.of(BodyMuscle.BodyView.FRONT,
                BodyMuscle.BodyView.BACK, BodyMuscle.BodyView.AUX)) {
            for (BodyMuscle muscle : BodyMuscle.inView(view)) {
                order.add(muscle.id());
            }
        }
        return List.copyOf(order);
    }

    /**
     * 语言切换后刷新静态文案（标题、图例默认项、说明）。
     *
     * <p>模型里的自定义图例/来源说明不会被覆盖；默认项按当前语言重译。
     * 若调用方持有自定义文案模型，建议直接重建模型后 {@link #setModel(BodyMapModel)}。</p>
     */
    public void refreshTexts() {
        this.texts = BodyMapTexts.current();
        frontCaption.setText(texts.frontCaption());
        backCaption.setText(texts.backCaption());
        auxCaption.setText(texts.auxCaption());
        legendTitle.setText(texts.legendTitle());
        textListPane.setText(texts.textListTitle());
        textListHint.setText(texts.textListHint());
        for (Map.Entry<BodyMuscle, Label> entry : auxLabels.entrySet()) {
            entry.getValue().setText(texts.muscleNameOnly(entry.getKey()));
        }
        renderModel();
    }

    // ---------------------------------------------------------------- 构图

    private void buildChrome() {
        content.getStyleClass().add("body-map-content");
        content.setFillWidth(true);

        windowLabel.getStyleClass().add("body-map-window");
        windowLabel.setWrapText(true);
        windowLabel.setManaged(false);
        windowLabel.setVisible(false);

        frontCaption.getStyleClass().add("body-map-caption");
        backCaption.getStyleClass().add("body-map-caption");
        auxCaption.getStyleClass().add("body-map-caption");
        legendTitle.getStyleClass().add("body-map-legend-title");
        legendTitle.setText(texts.legendTitle());

        Pane frontCanvas = createBodyCanvas(BodyMuscle.BodyView.FRONT);
        Pane backCanvas = createBodyCanvas(BodyMuscle.BodyView.BACK);
        VBox frontColumn = new VBox(ThemeTokens.Spacing.XS, frontCaption, frontCanvas);
        VBox backColumn = new VBox(ThemeTokens.Spacing.XS, backCaption, backCanvas);
        frontColumn.setAlignment(Pos.TOP_CENTER);
        backColumn.setAlignment(Pos.TOP_CENTER);
        HBox bodiesRow = new HBox(ThemeTokens.Spacing.XL, frontColumn, backColumn);
        bodiesRow.getStyleClass().add("body-map-views");
        bodiesRow.setAlignment(Pos.TOP_CENTER);

        buildAuxItems();
        auxRow.getStyleClass().add("body-map-aux-row");
        auxRow.setAlignment(Pos.CENTER_LEFT);
        auxRow.getChildren().addAll(auxCaption, auxItems);

        detailLabel.getStyleClass().add("body-map-detail");
        detailLabel.setWrapText(true);
        detailLabel.setMaxWidth(720);
        detailLabel.setAccessibleRole(AccessibleRole.TEXT);

        legendPane.getStyleClass().add("body-map-legend");
        legendPane.setAlignment(Pos.CENTER_LEFT);
        legendPane.setPrefWrapLength(560);
        legendBox.getStyleClass().add("body-map-legend-box");
        legendBox.getChildren().addAll(legendTitle, legendPane);

        dataSourceLabel.getStyleClass().add("body-map-data-source");
        dataSourceLabel.setWrapText(true);
        dataSourceLabel.setMaxWidth(720);
        disclaimerLabel.getStyleClass().add("body-map-disclaimer");
        disclaimerLabel.setWrapText(true);
        disclaimerLabel.setMaxWidth(720);

        textListHint.getStyleClass().add("body-map-text-list-hint");
        textListHint.setWrapText(true);
        textListArea.getStyleClass().add("body-map-text-list");
        textListArea.setEditable(false);
        textListArea.setWrapText(true);
        textListArea.setPrefRowCount(9);
        textListArea.setFocusTraversable(true);
        textListPane = new TitledPane();
        textListPane.getStyleClass().add("body-map-text-list-pane");
        textListPane.setText(texts.textListTitle());
        textListPane.setContent(new VBox(ThemeTokens.Spacing.XS, textListHint, textListArea));
        textListPane.setExpanded(false);

        content.getChildren().addAll(windowLabel, bodiesRow, detailLabel, auxRow, legendBox,
                dataSourceLabel, disclaimerLabel, textListPane);
        frontCaption.setText(texts.frontCaption());
        backCaption.setText(texts.backCaption());
        auxCaption.setText(texts.auxCaption());
        textListHint.setText(texts.textListHint());
    }

    /** 创建一个人体画布：先放不可交互的轮廓，再放可聚焦的肌群节点。 */
    private Pane createBodyCanvas(BodyMuscle.BodyView view) {
        Pane canvas = new Pane();
        canvas.getStyleClass().add("body-map-canvas");
        canvas.getStyleClass().add(view == BodyMuscle.BodyView.FRONT ? "body-map-front" : "body-map-back");
        canvas.setPrefSize(BodyMuscleGeometry.VIEW_WIDTH, BodyMuscleGeometry.VIEW_HEIGHT);
        canvas.setMinSize(BodyMuscleGeometry.VIEW_WIDTH, BodyMuscleGeometry.VIEW_HEIGHT);
        canvas.setMaxSize(BodyMuscleGeometry.VIEW_WIDTH, BodyMuscleGeometry.VIEW_HEIGHT);
        for (String silhouette : BodyMuscleGeometry.silhouettePaths()) {
            SVGPath outline = new SVGPath();
            outline.setContent(silhouette);
            outline.getStyleClass().add("body-map-silhouette");
            outline.setMouseTransparent(true);
            outline.setFocusTraversable(false);
            outline.setPickOnBounds(false);
            canvas.getChildren().add(outline);
        }
        for (BodyMuscle muscle : BodyMuscle.inView(view)) {
            canvas.getChildren().add(createMuscleNode(muscle));
        }
        return canvas;
    }

    /** 辅助区域（有氧）胶囊：形状节点负责数据样式与交互，文字标签只做视觉说明。 */
    private void buildAuxItems() {
        auxItems.getChildren().clear();
        auxItems.getStyleClass().add("body-map-aux-items");
        auxLabels.clear();
        for (BodyMuscle muscle : BodyMuscle.inView(BodyMuscle.BodyView.AUX)) {
            SVGPath pill = createMuscleNode(muscle);
            pill.getStyleClass().add("body-map-aux-shape");
            Label label = new Label(texts.muscleNameOnly(muscle));
            label.getStyleClass().add("body-map-aux-label");
            label.setMouseTransparent(true);
            label.setFocusTraversable(false);
            auxLabels.put(muscle, label);
            StackPane item = new StackPane(pill, label);
            item.getStyleClass().add("body-map-aux-item");
            item.setPrefSize(BodyMuscleGeometry.AUX_WIDTH, BodyMuscleGeometry.AUX_HEIGHT);
            item.setMinSize(BodyMuscleGeometry.AUX_WIDTH, BodyMuscleGeometry.AUX_HEIGHT);
            item.setMaxSize(BodyMuscleGeometry.AUX_WIDTH, BodyMuscleGeometry.AUX_HEIGHT);
            auxItems.getChildren().add(item);
        }
    }

    private SVGPath createMuscleNode(BodyMuscle muscle) {
        SVGPath node = new SVGPath();
        node.setContent(BodyMuscleGeometry.musclePath(muscle));
        node.getStyleClass().add(MUSCLE_STYLE_CLASS);
        node.getStyleClass().add(LEVEL_STYLE_PREFIX + "0");
        node.setFocusTraversable(true);
        node.setPickOnBounds(false);
        node.setCursor(Cursor.HAND);
        node.setAccessibleRole(AccessibleRole.BUTTON);
        node.setAccessibleText(texts.muscleLabel(muscle));
        node.setOnMouseClicked(event -> {
            if (event.getButton() == MouseButton.PRIMARY) {
                selectMuscle(muscle, true);
                event.consume();
            }
        });
        node.setOnMouseEntered(event -> showDetail(muscle));
        node.setOnMouseExited(event -> restoreDetail());
        node.focusedProperty().addListener((observable, wasFocused, focused) -> {
            if (focused) {
                showDetail(muscle);
            } else {
                restoreDetail();
            }
        });
        node.setOnKeyPressed(event -> handleKeyPressed(muscle, event));
        Tooltip tooltip = new Tooltip(texts.muscleLabel(muscle));
        tooltip.getStyleClass().add("body-map-tooltip");
        tooltip.setWrapText(true);
        tooltip.setMaxWidth(340);
        tooltip.setShowDelay(Duration.millis(220));
        Tooltip.install(node, tooltip);
        muscleNodes.put(muscle, node);
        muscleTooltips.put(muscle, tooltip);
        return node;
    }

    // ---------------------------------------------------------------- 渲染

    private void renderModel() {
        BodyMapModel current = model.get();
        windowLabel.setText(current.windowLabel().isBlank() ? ""
                : texts.windowPrefix() + current.windowLabel());
        boolean showWindow = !current.windowLabel().isBlank();
        windowLabel.setManaged(showWindow);
        windowLabel.setVisible(showWindow);

        String sourceText = effectiveDataSourceNote();
        dataSourceLabel.setText(sourceText);
        dataSourceLabel.setManaged(!sourceText.isBlank());
        dataSourceLabel.setVisible(!sourceText.isBlank());

        String notice = effectiveDisclaimer();
        disclaimerLabel.setText(notice);
        disclaimerLabel.setManaged(!notice.isBlank());
        disclaimerLabel.setVisible(!notice.isBlank());

        renderLegend();
        applyNodeStates();
        applySelectionStyles();
        restoreDetail();

        String summary = getTextSummary();
        textListArea.setText(summary);
        textListArea.setAccessibleText(summary);
        setAccessibleText(summary);
        setAccessibleHelp(notice);
    }

    /** 把当前数据状态写到每个肌群节点的样式类/提示/无障碍文本上。 */
    private void applyNodeStates() {
        BodyMapModel current = model.get();
        for (BodyMuscle muscle : BodyMuscle.values()) {
            SVGPath node = muscleNodes.get(muscle);
            MuscleState state = current.stateOf(muscle);
            if (node == null || state == null) {
                continue;
            }
            node.getStyleClass().removeAll(STATE_STYLE_CLASSES);
            node.getStyleClass().add(LEVEL_STYLE_PREFIX + state.level());
            if (state.plannedSets() > 0) {
                node.getStyleClass().add(PLANNED_STYLE_CLASS);
            }
            if (state.plannedOnly()) {
                node.getStyleClass().add(PLANNED_ONLY_STYLE_CLASS);
            }
            if (state.isRecent(BodyMapData.RECENT_WINDOW_DAYS)) {
                node.getStyleClass().add(RECENT_STYLE_CLASS);
            }
            if (state.target()) {
                node.getStyleClass().add(TARGET_STYLE_CLASS);
            }
            String description = texts.describe(state);
            node.setAccessibleText(description);
            node.setAccessibleHelp(effectiveDisclaimer());
            Tooltip tooltip = muscleTooltips.get(muscle);
            if (tooltip != null) {
                tooltip.setText(texts.tooltip(state, current.thresholds()));
            }
        }
    }

    private void renderLegend() {
        List<LegendEntry> entries = model.get().legend();
        legendBox.setManaged(!entries.isEmpty());
        legendBox.setVisible(!entries.isEmpty());
        legendPane.getChildren().clear();
        for (LegendEntry entry : entries) {
            Rectangle swatch = new Rectangle(14, 14);
            swatch.setArcWidth(4);
            swatch.setArcHeight(4);
            swatch.getStyleClass().add("body-map-legend-swatch");
            if (entry.level() >= 0) {
                swatch.getStyleClass().add(LEVEL_STYLE_PREFIX + entry.level());
            }
            if (entry.noData()) {
                swatch.getStyleClass().add("body-map-no-data");
            }
            if (entry.planned()) {
                swatch.getStyleClass().add(PLANNED_STYLE_CLASS);
            }
            if (entry.recent()) {
                swatch.getStyleClass().add(RECENT_STYLE_CLASS);
            }
            if (entry.target()) {
                swatch.getStyleClass().add(TARGET_STYLE_CLASS);
            }
            Label label = new Label(retranslatedLabel(entry));
            label.getStyleClass().add("body-map-legend-label");
            label.setAccessibleRole(AccessibleRole.TEXT);
            String description = retranslatedDescription(entry);
            if (!description.isBlank()) {
                label.setAccessibleHelp(description);
                Tooltip tooltip = new Tooltip(description);
                tooltip.getStyleClass().add("body-map-tooltip");
                tooltip.setWrapText(true);
                tooltip.setMaxWidth(340);
                Tooltip.install(label, tooltip);
            }
            HBox item = new HBox(ThemeTokens.Spacing.XS, swatch, label);
            item.getStyleClass().add("body-map-legend-item");
            item.setAlignment(Pos.CENTER_LEFT);
            item.setAccessibleRole(AccessibleRole.TEXT);
            item.setAccessibleText(label.getText() + (description.isBlank() ? "" : "，" + description));
            legendPane.getChildren().add(item);
        }
    }

    /** 默认图例项按当前语言重译；自定义条目保持原样。 */
    private String retranslatedLabel(LegendEntry entry) {
        BodyMapModel current = model.get();
        return switch (entry.id()) {
            case "no-data" -> texts.legendNoData();
            case "level-1" -> texts.legendLevel(1, current.thresholds());
            case "level-2" -> texts.legendLevel(2, current.thresholds());
            case "level-3" -> texts.legendLevel(3, current.thresholds());
            case "level-4" -> texts.legendLevel(4, current.thresholds());
            case "planned" -> texts.legendPlanned();
            case "recent" -> texts.legendRecent();
            case "target" -> texts.legendTarget();
            default -> entry.label();
        };
    }

    private String retranslatedDescription(LegendEntry entry) {
        return switch (entry.id()) {
            case "no-data" -> texts.legendNoDataDescription();
            case "level-1", "level-2", "level-3", "level-4" -> texts.legendLevelDescription();
            case "planned" -> texts.legendPlannedDescription();
            case "recent" -> texts.legendRecentDescription();
            case "target" -> texts.legendTargetDescription();
            default -> entry.description();
        };
    }

    private String effectiveDataSourceNote() {
        String note = model.get().dataSourceNote();
        if (note.equals(BodyMapTexts.chinese().dataSourceNote())
                || note.equals(BodyMapTexts.english().dataSourceNote())) {
            return texts.dataSourceNote();
        }
        return note;
    }

    private String effectiveDisclaimer() {
        String notice = model.get().disclaimer();
        if (notice.equals(BodyMapTexts.chinese().disclaimer())
                || notice.equals(BodyMapTexts.english().disclaimer())) {
            return texts.disclaimer();
        }
        return notice;
    }

    // ---------------------------------------------------------------- 交互

    private void selectMuscle(BodyMuscle muscle, boolean fireCallback) {
        selectedMuscleId.set(muscle.id());
        applySelectionStyles();
        showDetail(muscle);
        Consumer<String> callback = onMuscleSelected;
        if (fireCallback && callback != null) {
            callback.accept(muscle.id());
        }
    }

    private void applySelectionStyles() {
        String selected = selectedMuscleId.get();
        for (Map.Entry<BodyMuscle, SVGPath> entry : muscleNodes.entrySet()) {
            boolean isSelected = selected != null && selected.equals(entry.getKey().id());
            entry.getValue().getStyleClass().remove(SELECTED_STYLE_CLASS);
            if (isSelected) {
                entry.getValue().getStyleClass().add(SELECTED_STYLE_CLASS);
            }
        }
    }

    private void showDetail(BodyMuscle muscle) {
        MuscleState state = model.get().stateOf(muscle);
        if (state == null) {
            detailLabel.setText(texts.detailPlaceholder());
            return;
        }
        detailLabel.setText(texts.describe(state));
        detailLabel.setAccessibleText(texts.describe(state));
    }

    private void restoreDetail() {
        String selected = selectedMuscleId.get();
        if (selected != null) {
            BodyMuscle.fromId(selected).ifPresent(this::showDetail);
            return;
        }
        detailLabel.setText(texts.detailPlaceholder());
        detailLabel.setAccessibleText(texts.detailPlaceholder());
    }

    private void handleKeyPressed(BodyMuscle muscle, KeyEvent event) {
        KeyCode code = event.getCode();
        if (code == KeyCode.ENTER || code == KeyCode.SPACE) {
            selectMuscle(muscle, true);
            event.consume();
            return;
        }
        if (code == KeyCode.LEFT || code == KeyCode.RIGHT
                || code == KeyCode.UP || code == KeyCode.DOWN) {
            moveFocus(muscle, code);
            event.consume();
            return;
        }
        if (code == KeyCode.HOME) {
            focusFirstMuscle();
            event.consume();
            return;
        }
        if (code == KeyCode.END) {
            focusLastMuscle();
            event.consume();
            return;
        }
        if (code == KeyCode.ESCAPE) {
            clearSelection();
            event.consume();
        }
    }

    /**
     * 方向键移动：优先按屏幕坐标选择该方向上最近的肌群节点（主方向距离 + 2×垂直偏移），
     * 找不到时按枚举顺序回退到相邻节点（循环）。
     */
    private void moveFocus(BodyMuscle muscle, KeyCode direction) {
        SVGPath currentNode = muscleNodes.get(muscle);
        if (currentNode == null) {
            return;
        }
        Point2D center = centerInScene(currentNode);
        BodyMuscle best = null;
        double bestScore = Double.MAX_VALUE;
        for (BodyMuscle candidate : BodyMuscle.values()) {
            if (candidate == muscle) {
                continue;
            }
            SVGPath candidateNode = muscleNodes.get(candidate);
            if (candidateNode == null || !candidateNode.isVisible()) {
                continue;
            }
            Point2D candidateCenter = centerInScene(candidateNode);
            double dx = candidateCenter.getX() - center.getX();
            double dy = candidateCenter.getY() - center.getY();
            double main;
            double perpendicular;
            switch (direction) {
                case LEFT -> {
                    if (dx > -1) {
                        continue;
                    }
                    main = -dx;
                    perpendicular = Math.abs(dy);
                }
                case RIGHT -> {
                    if (dx < 1) {
                        continue;
                    }
                    main = dx;
                    perpendicular = Math.abs(dy);
                }
                case UP -> {
                    if (dy > -1) {
                        continue;
                    }
                    main = -dy;
                    perpendicular = Math.abs(dx);
                }
                case DOWN -> {
                    if (dy < 1) {
                        continue;
                    }
                    main = dy;
                    perpendicular = Math.abs(dx);
                }
                default -> {
                    continue;
                }
            }
            double score = main + 2 * perpendicular;
            if (score < bestScore) {
                bestScore = score;
                best = candidate;
            }
        }
        if (best != null) {
            requestFocusOn(best);
            return;
        }
        // 边界回退：按枚举顺序循环移动，避免方向键“卡住”。
        List<BodyMuscle> ordered = BodyMuscle.all();
        int index = ordered.indexOf(muscle);
        int delta = direction == KeyCode.LEFT || direction == KeyCode.UP ? -1 : 1;
        int next = Math.floorMod(index + delta, ordered.size());
        requestFocusOn(ordered.get(next));
    }

    private void focusFirstMuscle() {
        BodyMuscle first = BodyMuscle.values()[0];
        requestFocusOn(first);
    }

    private void focusLastMuscle() {
        BodyMuscle last = BodyMuscle.values()[BodyMuscle.values().length - 1];
        requestFocusOn(last);
    }

    private void requestFocusOn(BodyMuscle muscle) {
        SVGPath node = muscleNodes.get(muscle);
        if (node != null) {
            node.requestFocus();
        }
    }

    private static Point2D centerInScene(Node node) {
        Bounds bounds = node.localToScene(node.getBoundsInLocal());
        return new Point2D(bounds.getMinX() + bounds.getWidth() / 2,
                bounds.getMinY() + bounds.getHeight() / 2);
    }

    // ---------------------------------------------------------------- 布局

    @Override
    protected void layoutChildren() {
        Insets insets = getInsets();
        double x = insets.getLeft();
        double y = insets.getTop();
        double width = Math.max(0, getWidth() - insets.getLeft() - insets.getRight());
        double height = Math.max(0, getHeight() - insets.getTop() - insets.getBottom());
        content.resizeRelocate(x, y, width, height);
    }

    @Override
    protected double computePrefWidth(double height) {
        Insets insets = getInsets();
        return content.prefWidth(-1) + insets.getLeft() + insets.getRight();
    }

    @Override
    protected double computePrefHeight(double width) {
        Insets insets = getInsets();
        double contentWidth = width <= 0 ? content.prefWidth(-1)
                : Math.max(0, width - insets.getLeft() - insets.getRight());
        return content.prefHeight(contentWidth) + insets.getTop() + insets.getBottom();
    }
}

