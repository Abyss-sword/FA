package application.analysis;

import java.time.LocalDate;

/**
 * 序列缺失区间：两个有数据日期之间、按该序列节奏应有却没有记录的连续日期。
 *
 * <p>只描述“没有记录”，不推断原因；用于 UI 断点/提示与数据完整度判定。</p>
 *
 * @param from   缺失区间起始日（含）
 * @param to     缺失区间结束日（含）
 * @param days   缺失天数（>=1）
 * @param reason 人类可读原因（如“每日测量序列存在中断”）
 */
public record AnalysisGap(LocalDate from, LocalDate to, int days, String reason) {

    public AnalysisGap {
        if (from == null || to == null) {
            throw new IllegalArgumentException("缺失区间起止日期不能为空");
        }
        if (from.isAfter(to)) {
            throw new IllegalArgumentException("缺失区间开始日期不能晚于结束日期：" + from + " > " + to);
        }
        long expected = java.time.temporal.ChronoUnit.DAYS.between(from, to) + 1;
        if (days < 1) {
            throw new IllegalArgumentException("缺失天数必须 >= 1");
        }
        if (days != expected) {
            throw new IllegalArgumentException("缺失天数与区间不一致：" + days + " vs " + expected);
        }
        reason = reason == null ? "" : reason.trim();
    }
}
