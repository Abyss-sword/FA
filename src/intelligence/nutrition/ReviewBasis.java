package intelligence.nutrition;

/**
 * 周报统计口径：自然周（ISO 周一至周日）或明确滚动 7 日。
 *
 * <p>两种口径都会写入输出窗口；不允许拿全历史或其他窗口的数字冒充本周。</p>
 */
public enum ReviewBasis {
    /** 自然周：ISO 周一 00:00 至周日 24:00（按用户时区的本地日期边界）。 */
    NATURAL_WEEK,
    /** 滚动 7 日：以参考日为终点（含）的最近 7 个本地日历日。 */
    ROLLING_7D
}
