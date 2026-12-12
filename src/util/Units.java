package util;

/**
 * 单位系统：数据统一以 kg / cm 存储，界面按用户选择显示 kg/lb、cm/in。
 */
public final class Units {

    public static final String KEY_WEIGHT = "unit.weight";   // KG / LB
    public static final String KEY_LENGTH = "unit.length";   // CM / IN

    private static final double LB_PER_KG = 2.2046226218;
    private static final double CM_PER_IN = 2.54;

    /** 仅测试使用：强制单位，null 表示按偏好读取。 */
    private static volatile Boolean forcedPounds;
    private static volatile Boolean forcedInches;

    private Units() {
    }

    public static boolean pounds() {
        if (forcedPounds != null) {
            return forcedPounds;
        }
        return "LB".equalsIgnoreCase(AppPreferences.getString(KEY_WEIGHT, "KG"));
    }

    public static boolean inches() {
        if (forcedInches != null) {
            return forcedInches;
        }
        return "IN".equalsIgnoreCase(AppPreferences.getString(KEY_LENGTH, "CM"));
    }

    /** 仅测试使用。 */
    static void forceUnitsForTesting(Boolean pounds, Boolean inches) {
        forcedPounds = pounds;
        forcedInches = inches;
    }

    public static String weightUnit() {
        return pounds() ? "lb" : "kg";
    }

    /** 训练量单位（随重量单位变化，组=次数）。 */
    public static String volumeUnit() {
        return weightUnit() + "·" + LanguageManager.getInstance().getString("unit.reps.abbr");
    }

    public static String lengthUnit() {
        return inches() ? "in" : "cm";
    }

    // ---------- 重量 ----------
    public static double weightToDisplay(double kg) {
        return pounds() ? kg * LB_PER_KG : kg;
    }

    public static double weightToStorage(double displayValue) {
        return pounds() ? displayValue / LB_PER_KG : displayValue;
    }

    public static int weightToStorageInt(double displayValue) {
        return (int) Math.round(weightToStorage(displayValue));
    }

    public static int weightToDisplayInt(double kg) {
        return (int) Math.round(weightToDisplay(kg));
    }

    /** 训练量（kg×次）换算显示值。 */
    public static double volumeToDisplay(double kgVolume) {
        return pounds() ? kgVolume * LB_PER_KG : kgVolume;
    }

    public static String formatVolume(double kgVolume) {
        return String.format("%.0f", volumeToDisplay(kgVolume));
    }

    public static String formatWeight(double kg) {
        return String.format("%.1f", weightToDisplay(kg));
    }

    public static String formatWeightInt(double kg) {
        return String.valueOf(weightToDisplayInt(kg));
    }

    /** 紧凑显示：整数不带小数，2.5kg 保留小数。 */
    public static String formatWeightCompact(double kg) {
        double value = weightToDisplay(kg);
        if (Math.abs(value - Math.rint(value)) < 1e-9) {
            return String.valueOf((long) Math.rint(value));
        }
        return String.format(java.util.Locale.ROOT, "%.2f", value)
                .replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    // ---------- 长度 ----------
    public static double lengthToDisplay(double cm) {
        return inches() ? cm / CM_PER_IN : cm;
    }

    public static double lengthToStorage(double displayValue) {
        return inches() ? displayValue * CM_PER_IN : displayValue;
    }

    public static String formatLength(double cm) {
        return String.format("%.1f", lengthToDisplay(cm));
    }

    /** 把本地化标签里的 kg/cm 单位替换成当前显示单位。 */
    public static String localizeUnitSuffix(String label) {
        if (label == null) {
            return "";
        }
        return label.replace("cm", lengthUnit())
                .replace("CM", lengthUnit())
                .replace("kg", weightUnit())
                .replace("KG", weightUnit());
    }
}
