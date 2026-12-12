package service;

import java.util.Locale;
import java.util.OptionalDouble;

/**
 * RPE 取值规则（M1-07：未填写不能默认 8 冒充实测）。
 *
 * <p>记录约定：会话/训练记录级 RPE 沿用既有 0 哨兵表示「未记录」（0 不是有效 RPE 值）；
 * 组级 RPE 使用 {@code TrainingSet.rpe} 的 null 表示未记录（数据库为 NULL）。
 * 解析只接受 1.0–10.0 的有限数值；空串、空白、非法文本、越界、NaN/Infinity 一律视为未记录。
 */
public final class RpeRules {

    /** 会话/训练记录级「未记录」哨兵（既有数据约定）。 */
    public static final double UNRECORDED_SESSION = 0.0;
    /** 有效 RPE 下限。 */
    public static final double MIN = 1.0;
    /** 有效 RPE 上限。 */
    public static final double MAX = 10.0;

    private RpeRules() {
    }

    /** 解析用户输入的 RPE；未填写或非法时返回空，调用方决定如何表示「未记录」。 */
    public static OptionalDouble parse(String text) {
        if (text == null) {
            return OptionalDouble.empty();
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return OptionalDouble.empty();
        }
        try {
            double value = Double.parseDouble(trimmed);
            if (!Double.isFinite(value) || value < MIN || value > MAX) {
                return OptionalDouble.empty();
            }
            return OptionalDouble.of(value);
        } catch (NumberFormatException e) {
            return OptionalDouble.empty();
        }
    }

    /** 会话/训练记录级：未填写或非法返回 {@link #UNRECORDED_SESSION}，绝不回落到 8。 */
    public static double parseSessionOrUnrecorded(String text) {
        return parse(text).orElse(UNRECORDED_SESSION);
    }

    /** 组级：未填写或非法返回 null（TrainingSet.rpe 用 null 表示未知）。 */
    public static Double parseSetOrNull(String text) {
        OptionalDouble parsed = parse(text);
        return parsed.isPresent() ? parsed.getAsDouble() : null;
    }

    /** 会话/训练记录级 RPE 是否为已记录的有效值。 */
    public static boolean isRecorded(double sessionRpe) {
        return sessionRpe >= MIN && sessionRpe <= MAX;
    }

    /** 会话/训练记录级 RPE 的界面文本；未记录时返回空串而不是 0/8。 */
    public static String formatOptional(double sessionRpe) {
        return isRecorded(sessionRpe) ? String.format(Locale.ROOT, "%.1f", sessionRpe) : "";
    }
}