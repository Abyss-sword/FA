package ui.coach;

import application.analysis.core.GoalMetricCatalog;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Control;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import ui.components.SectionHeader;
import ui.content.ContentDocument;
import ui.content.ContentRenderer;
import ui.design.ThemeTokens;
import util.LanguageManager;

import java.text.MessageFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * 自适应 UI 的纯布局工具：卡片、徽标、键值行、证据胶囊、字段校验与数值格式化。
 *
 * <p>这里只做“怎么显示”，不做业务判断；颜色全部走 {@code fa-*} / {@code adaptive-*}
 * 样式类，四套主题跟随 token。文案全部来自 messages 资源，中英对称。</p>
 */
final class AdaptiveCards {

    /** 徽标语义；只映射到样式类，不传颜色值。 */
    enum Tone {
        NEUTRAL, PRIMARY, INFO, SUCCESS, WARNING, DANGER
    }

    private static final DateTimeFormatter DATE_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT);
    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT);

    private AdaptiveCards() {
    }

    // ------------------------------------------------------------------
    // 文案 / 标签
    // ------------------------------------------------------------------

    static String text(String key) {
        return LanguageManager.getInstance().getString(key);
    }

    static String text(String key, Object... args) {
        String pattern = LanguageManager.getInstance().getString(key);
        if (pattern == null || args == null || args.length == 0) {
            return pattern == null ? key : pattern;
        }
        try {
            return new MessageFormat(pattern, Locale.ROOT).format(args);
        } catch (IllegalArgumentException malformed) {
            return pattern;
        }
    }

    /** 资源缺失时返回 fallback，避免把 key 或内部代码直接暴露给用户。 */
    static String textOr(String key, String fallback) {
        String value = LanguageManager.getInstance().getString(key);
        return value == null || value.equals(key) ? fallback : value;
    }

    static String goalType(String code) {
        return textOr("adaptive.goalType." + code, code == null ? "" : code);
    }

    static String direction(String code) {
        return textOr("adaptive.direction." + code, code == null ? "" : code);
    }

    static String action(String code) {
        return textOr("adaptive.action." + code, code == null ? "" : code);
    }

    static String reason(String code) {
        return textOr("adaptive.reason." + code, code == null ? "" : code);
    }

    static String confidence(String code) {
        return textOr("adaptive.confidence." + code, code == null ? "" : code);
    }

    static String achievement(String code) {
        return textOr("adaptive.achievement." + code, code == null ? "" : code);
    }

    static String origin(String code) {
        return textOr("adaptive.origin." + code, code == null ? "" : code);
    }

    static String proposalState(String code) {
        return textOr("adaptive.proposal.state." + code, code == null ? "" : code);
    }

    static String outcomeStatus(String code) {
        return textOr("adaptive.outcome.status." + code, code == null ? "" : code);
    }

    static String execution(String code) {
        return textOr("adaptive.outcome.execution." + code, code == null ? "" : code);
    }

    static String evidenceType(String code) {
        return textOr("adaptive.evidence.type." + code, code == null ? "" : code);
    }

    static String limitation(String code) {
        return textOr("adaptive.limitation." + code, code == null ? "" : code);
    }

    static String confounder(String code) {
        return textOr("adaptive.outcome.confounder." + code, code == null ? "" : code);
    }

    static String lifecycleTask(String code) {
        return textOr("adaptive.lifecycle.task." + code, code == null ? "" : code);
    }

    static String lifecycleStatus(String code) {
        return textOr("adaptive.lifecycle.status." + code, code == null ? "" : code);
    }

    static String unit(String unit) {
        if (unit == null || unit.isBlank()) {
            return "";
        }
        return textOr("adaptive.unit." + unit, unit);
    }

    static String metricLabel(GoalMetricCatalog.MetricOption option) {
        if (option == null) {
            return "";
        }
        boolean chinese = LanguageManager.getInstance().getCurrentLanguage()
                == LanguageManager.Language.CHINESE;
        String label = chinese ? option.labelZh() : option.labelEn();
        if (label == null || label.isBlank()) {
            label = chinese ? option.labelEn() : option.labelZh();
        }
        return label == null || label.isBlank() ? option.metricId() : label;
    }

    static String metricLabel(String metricId) {
        if (metricId == null || metricId.isBlank()) {
            return "—";
        }
        for (String type : List.of(GoalMetricCatalog.GOAL_STRENGTH,
                GoalMetricCatalog.GOAL_HYPERTROPHY, GoalMetricCatalog.GOAL_FAT_LOSS,
                GoalMetricCatalog.GOAL_RECOVERY, GoalMetricCatalog.GOAL_CONSISTENCY)) {
            for (GoalMetricCatalog.MetricOption option : GoalMetricCatalog.forGoalType(type)) {
                if (metricId.equals(option.metricId())) {
                    return metricLabel(option);
                }
            }
        }
        return metricId;
    }

    // ------------------------------------------------------------------
    // 数字 / 日期
    // ------------------------------------------------------------------

    static String number(Double value) {
        return value == null || !Double.isFinite(value) ? "—" : number(value.doubleValue());
    }

    static String number(double value) {
        if (!Double.isFinite(value)) {
            return "—";
        }
        if (Math.abs(value - Math.rint(value)) < 1e-9) {
            return String.format(Locale.ROOT, "%.0f", value);
        }
        return String.format(Locale.ROOT, "%.1f", value);
    }

    /** 数值 + 单位；ratio 保留两位，其余与 {@link #number(double)} 一致。 */
    static String amount(Double value, String unit) {
        if (value == null || !Double.isFinite(value)) {
            return "—";
        }
        String numeric = "ratio".equals(unit)
                ? String.format(Locale.ROOT, "%.2f", value)
                : number(value.doubleValue());
        String suffix = unit(unit);
        return suffix.isBlank() ? numeric : numeric + " " + suffix;
    }

    static String percent(double ratio) {
        if (!Double.isFinite(ratio)) {
            return "—";
        }
        return number(ratio * 100.0) + "%";
    }

    static String signedPercent(double ratio) {
        String formatted = percent(Math.abs(ratio));
        return ratio > 0 ? "+" + formatted : ratio < 0 ? "-" + formatted : formatted;
    }

    static String range(Double low, Double high, String unit) {
        if (low == null && high == null) {
            return "—";
        }
        String suffix = unit(unit);
        String text;
        if (low != null && high != null) {
            text = number(low) + " – " + number(high);
        } else {
            text = number(low == null ? high : low);
        }
        return suffix.isBlank() ? text : text + " " + suffix;
    }

    static String date(String iso) {
        if (iso == null || iso.isBlank()) {
            return "—";
        }
        try {
            return DATE.format(LocalDate.parse(iso));
        } catch (RuntimeException ignored) {
            return iso;
        }
    }

    static String dateTime(String iso) {
        if (iso == null || iso.isBlank()) {
            return "—";
        }
        try {
            return DATE_TIME.format(Instant.parse(iso).atZone(ZoneId.systemDefault()));
        } catch (RuntimeException ignored) {
        }
        if (iso.length() >= 10) {
            try {
                return DATE.format(LocalDate.parse(iso.substring(0, 10)));
            } catch (RuntimeException ignored) {
            }
        }
        return iso;
    }

    /** 数据集版本可能很长，界面只显示可读前缀，完整值放 Tooltip。 */
    static String shortVersion(String version) {
        if (version == null || version.isBlank()) {
            return "—";
        }
        return version.length() <= 48 ? version : version.substring(0, 45) + "…";
    }

    static String shortId(String id) {
        if (id == null || id.isBlank()) {
            return "—";
        }
        return id.length() <= 24 ? id : id.substring(0, 21) + "…";
    }

    // ------------------------------------------------------------------
    // 容器 / 组件
    // ------------------------------------------------------------------

    static VBox card(String id) {
        VBox card = new VBox(ThemeTokens.Spacing.MD);
        card.setId(id);
        card.getStyleClass().add("adaptive-card");
        card.setMaxWidth(Double.MAX_VALUE);
        return card;
    }

    static SectionHeader sectionHeader(String key) {
        return new SectionHeader(text(key));
    }

    static Label badge(String value, Tone tone) {
        Label label = new Label(value == null ? "" : value);
        label.getStyleClass().add("adaptive-badge");
        label.getStyleClass().add("adaptive-badge-" + (tone == null ? "neutral"
                : tone.name().toLowerCase(Locale.ROOT)));
        return label;
    }

    static Label chip(String value) {
        Label label = new Label(value == null ? "" : value);
        label.getStyleClass().add("adaptive-chip");
        return label;
    }

    static Label note(String value) {
        Label label = new Label(value == null ? "" : value);
        label.getStyleClass().add("adaptive-note");
        label.setWrapText(true);
        label.setMaxWidth(Double.MAX_VALUE);
        return label;
    }

    static Label errorLabel() {
        Label label = new Label();
        label.getStyleClass().addAll("field-error-text", "adaptive-field-error");
        label.setWrapText(true);
        label.setVisible(false);
        label.setManaged(false);
        return label;
    }

    static void showError(Label label, String message) {
        if (label == null) {
            return;
        }
        label.setText(message == null ? "" : message);
        label.setVisible(true);
        label.setManaged(true);
    }

    static void clearError(Label label) {
        if (label == null) {
            return;
        }
        label.setText("");
        label.setVisible(false);
        label.setManaged(false);
    }

    static void markInvalid(Control control, Label error, String message) {
        if (control != null && !control.getStyleClass().contains("field-invalid")) {
            control.getStyleClass().add("field-invalid");
        }
        showError(error, message);
    }

    static void clearInvalid(Control control, Label error) {
        if (control != null) {
            control.getStyleClass().remove("field-invalid");
        }
        clearError(error);
    }

    static GridPane keyValueGrid() {
        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(6);
        grid.getStyleClass().add("adaptive-kv-grid");
        ColumnConstraints keyColumn = new ColumnConstraints();
        keyColumn.setMinWidth(96);
        keyColumn.setPrefWidth(112);
        keyColumn.setMaxWidth(170);
        ColumnConstraints valueColumn = new ColumnConstraints();
        valueColumn.setHgrow(Priority.ALWAYS);
        valueColumn.setFillWidth(true);
        grid.getColumnConstraints().addAll(keyColumn, valueColumn);
        return grid;
    }

    static Label kvKey(String key) {
        Label label = new Label(key == null ? "" : key);
        label.getStyleClass().add("adaptive-kv-key");
        label.setWrapText(true);
        label.setMinWidth(96);
        return label;
    }

    static Label kvValue(String value) {
        Label label = new Label(value == null ? "" : value);
        label.getStyleClass().add("adaptive-kv-value");
        label.setWrapText(true);
        label.setMaxWidth(Double.MAX_VALUE);
        return label;
    }

    static void addKeyValue(GridPane grid, int row, String key, Node value) {
        grid.add(kvKey(key), 0, row);
        grid.add(value == null ? kvValue("—") : value, 1, row);
        GridPane.setHgrow(grid.getChildren().get(grid.getChildren().size() - 1), Priority.ALWAYS);
    }

    static void addKeyValue(GridPane grid, int row, String key, String value) {
        addKeyValue(grid, row, key, kvValue(value));
    }

    static FlowPane chipRow() {
        FlowPane pane = new FlowPane();
        pane.setHgap(6);
        pane.setVgap(6);
        pane.setPrefWrapLength(420);
        return pane;
    }

    static HBox line(Node... nodes) {
        HBox box = new HBox(ThemeTokens.Spacing.SM);
        box.setAlignment(Pos.CENTER_LEFT);
        if (nodes != null) {
            for (Node node : nodes) {
                if (node != null) {
                    box.getChildren().add(node);
                }
            }
        }
        return box;
    }

    static Region spacer() {
        Region region = new Region();
        HBox.setHgrow(region, Priority.ALWAYS);
        return region;
    }

    static ProgressBar progressBar(double ratio) {
        ProgressBar bar = new ProgressBar(0);
        bar.getStyleClass().add("adaptive-progress");
        bar.setMaxWidth(Double.MAX_VALUE);
        bar.setPrefWidth(320);
        bar.setPrefHeight(8);
        return bar;
    }

    /** 决策理由/结论使用统一阅读排版，不用 TextArea 塞长文。 */
    static Node rationale(String text) {
        if (text == null || text.isBlank()) {
            return note("—");
        }
        ContentDocument document = ContentDocument.builder().paragraph(text).build();
        Node node = ContentRenderer.render(document);
        if (node instanceof Region region) {
            region.setMaxWidth(Double.MAX_VALUE);
        }
        return node;
    }

    static Label evidenceChip(String ref) {
        String type = "UNKNOWN";
        String id = ref == null ? "" : ref;
        if (ref != null) {
            int colon = ref.indexOf(':');
            if (colon > 0) {
                type = ref.substring(0, colon).trim();
                id = ref.substring(colon + 1).trim();
            }
        }
        String label = evidenceType(type) + " · " + shortId(id);
        Label chip = chip(label);
        if (ref != null && !ref.isBlank()) {
            installTooltip(chip, ref);
        }
        return chip;
    }

    static void installTooltip(Node node, String text) {
        if (node == null || text == null || text.isBlank()) {
            return;
        }
        Tooltip tooltip = new Tooltip(text);
        tooltip.setWrapText(true);
        tooltip.setMaxWidth(520);
        Tooltip.install(node, tooltip);
    }
}