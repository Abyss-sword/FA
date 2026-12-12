package ui;

import model.BodyMeasurement;
import util.LanguageManager;

/**
 * 身体数据文本格式化（从 MainView 抽出，供身体数据面板与历史对话框共用）。
 *
 * <p>原先格式化文本里写死了中文指标名，语言切换后不会翻译；现在统一走 i18n key
 * （body.data.metric.*），中英文切换后指标名称会跟随。
 */
public final class BodyDataFormat {

    private static final LanguageManager LANGUAGE = LanguageManager.getInstance();

    private BodyDataFormat() {
    }

    /**
     * 格式化一条身体数据为多行文本。
     *
     * @param measurement 身体数据；null 时返回“无数据”
     * @param label 标题前缀（如“当前数据”）
     * @return 可直接放进 TextArea 的文本
     */
    public static String format(BodyMeasurement measurement, String label) {
        if (measurement == null) {
            return LANGUAGE.getString("body.data.format.no.data");
        }
        StringBuilder sb = new StringBuilder();
        sb.append("## ").append(java.text.MessageFormat.format(LANGUAGE.getString("body.data.format.title"), label));
        if (measurement.getName() != null && !measurement.getName().isEmpty()) {
            sb.append(" · ").append(measurement.getName());
        }
        sb.append("\n\n");
        sb.append("- ").append(LANGUAGE.getString("body.data.date.label")).append(" ")
                .append(util.DateFormats.display(measurement.getDate())).append("\n");

        if (measurement.getHeight() != null) {
            sb.append("- ").append(LANGUAGE.getString("body.data.metric.height"))
                    .append(": ").append(util.Units.formatLength(measurement.getHeight()))
                    .append(" ").append(util.Units.lengthUnit()).append("\n");
        }
        if (measurement.getWeight() != null) {
            sb.append("- ").append(LANGUAGE.getString("body.data.metric.weight"))
                    .append(": ").append(util.Units.formatWeight(measurement.getWeight()))
                    .append(" ").append(util.Units.weightUnit()).append("\n");
        }
        if (measurement.getBodyFatPercentage() != null) {
            sb.append("- ").append(LANGUAGE.getString("body.data.metric.bodyFat"))
                    .append(String.format(": %.1f%%\n", measurement.getBodyFatPercentage()));
        }
        Double bmi = measurement.calculateBMI();
        if (bmi != null) {
            sb.append("- ").append(LANGUAGE.getString("body.data.metric.bmi"))
                    .append(String.format(": %.1f\n", bmi));
        }

        sb.append("\n### ").append(LANGUAGE.getString("body.data.format.circumference")).append("\n");
        appendCircumference(sb, "body.data.metric.arm", measurement.getArmCircumference());
        appendCircumference(sb, "body.data.metric.chest", measurement.getChestCircumference());
        appendCircumference(sb, "body.data.metric.waist", measurement.getWaistCircumference());
        appendCircumference(sb, "body.data.metric.forearm", measurement.getForearmCircumference());
        appendCircumference(sb, "body.data.metric.hip", measurement.getHipCircumference());
        appendCircumference(sb, "body.data.metric.thigh", measurement.getThighCircumference());
        appendCircumference(sb, "body.data.metric.calf", measurement.getCalfCircumference());
        appendCircumference(sb, "body.data.metric.neck", measurement.getNeckCircumference());
        return sb.toString();
    }

    private static void appendCircumference(StringBuilder sb, String key, Double value) {
        if (value != null) {
            sb.append("- ").append(String.format("%s: %s %s\n", LANGUAGE.getString(key),
                    util.Units.formatLength(value), util.Units.lengthUnit()));
        }
    }
}
