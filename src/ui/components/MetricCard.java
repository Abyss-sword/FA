package ui.components;

import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import ui.design.ThemeTokens;

/**
 * 指标卡：标签 + 数值 + 可选单位 / 提示 / 顶部强调色条。
 *
 * <p>纯 JavaFX 组合控件；数值按调用方格式化好的字符串传入（组件不做单位换算、
 * 不生成文案）。颜色由 {@code styles_components.css} 的 {@code fa-metric-card-*}
 * 样式类决定，跟随四套主题；强调色用 {@link Accent} 枚举映射到语义 token
 * （primary/success/warning/danger/info），不要传硬编码颜色。
 */
public class MetricCard extends VBox {

    /** 卡片顶部强调色；{@link #NEUTRAL} 使用主题边框色。 */
    public enum Accent {
        /** 不强调（中性）。 */
        NEUTRAL,
        /** 主强调色。 */
        PRIMARY,
        /** 成功色。 */
        SUCCESS,
        /** 警告色。 */
        WARNING,
        /** 危险色。 */
        DANGER,
        /** 信息色。 */
        INFO
    }

    private final Region accentBar = new Region();
    private final Label labelLabel = new Label();
    private final Label valueLabel = new Label();
    private final Label unitLabel = new Label();
    private final Label hintLabel = new Label();
    private final HBox valueRow;
    private Accent accent = Accent.NEUTRAL;

    /** 标签 + 数值。 */
    public MetricCard(String label, String value) {
        this(label, value, null, null);
    }

    /** 标签 + 数值 + 单位。 */
    public MetricCard(String label, String value, String unit) {
        this(label, value, unit, null);
    }

    /** 标签 + 数值 + 单位 + 提示。 */
    public MetricCard(String label, String value, String unit, String hint) {
        getStyleClass().add("fa-metric-card");
        setSpacing(ThemeTokens.Spacing.XS);

        accentBar.getStyleClass().add("fa-metric-card-accent");

        labelLabel.getStyleClass().add("fa-metric-card-label");
        valueLabel.getStyleClass().add("fa-metric-card-value");
        unitLabel.getStyleClass().add("fa-metric-card-unit");
        hintLabel.getStyleClass().add("fa-metric-card-hint");
        hintLabel.setWrapText(true);

        valueRow = new HBox(ThemeTokens.Spacing.XS, valueLabel, unitLabel);
        valueRow.setAlignment(Pos.BASELINE_LEFT);

        getChildren().addAll(accentBar, labelLabel, valueRow, hintLabel);
        setLabel(label);
        setValue(value);
        setUnit(unit);
        setHint(hint);
        setAccent(Accent.NEUTRAL);
    }

    /** 设置指标名（调用方文案）。 */
    public void setLabel(String label) {
        labelLabel.setText(label == null ? "" : label);
    }

    /** 设置数值文本（调用方负责单位换算与格式化）。 */
    public void setValue(String value) {
        valueLabel.setText(value == null ? "" : value);
    }

    /** 设置单位；{@code null}/空白时隐藏。 */
    public void setUnit(String unit) {
        boolean visible = unit != null && !unit.isBlank();
        unitLabel.setText(visible ? unit : "");
        unitLabel.setVisible(visible);
        unitLabel.setManaged(visible);
    }

    /** 设置辅助提示；{@code null}/空白时隐藏。 */
    public void setHint(String hint) {
        boolean visible = hint != null && !hint.isBlank();
        hintLabel.setText(visible ? hint : "");
        hintLabel.setVisible(visible);
        hintLabel.setManaged(visible);
    }

    /** 设置顶部强调色（语义枚举，不传颜色值）。 */
    public void setAccent(Accent accent) {
        this.accent = accent == null ? Accent.NEUTRAL : accent;
        accentBar.getStyleClass().removeIf(styleClass -> styleClass.startsWith("fa-metric-card-accent-"));
        accentBar.getStyleClass().add("fa-metric-card-accent-" + this.accent.name().toLowerCase(java.util.Locale.ROOT));
    }

    /** 当前强调色。 */
    public Accent getAccent() {
        return accent;
    }

    /** 指标名标签。 */
    public Label getLabelLabel() {
        return labelLabel;
    }

    /** 数值标签。 */
    public Label getValueLabel() {
        return valueLabel;
    }

    /** 单位标签。 */
    public Label getUnitLabel() {
        return unitLabel;
    }

    /** 提示标签。 */
    public Label getHintLabel() {
        return hintLabel;
    }

    /** 顶部强调色条（测试/扩展用）。 */
    public Region getAccentBar() {
        return accentBar;
    }

    /** 指标名文本。 */
    public String getLabelText() {
        return labelLabel.getText();
    }

    /** 数值文本。 */
    public String getValueText() {
        return valueLabel.getText();
    }

    /** 单位文本（未设置时为空串）。 */
    public String getUnitText() {
        return unitLabel.getText();
    }

    /** 提示文本（未设置时为空串）。 */
    public String getHintText() {
        return hintLabel.getText();
    }
}