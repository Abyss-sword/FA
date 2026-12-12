package intelligence.nutrition;

/**
 * 单日饮食记录完整度：决定该日能否进入 TDEE 候选的平均摄入。
 *
 * <p>缺失不等于 0：只有 COMPLETE 日才参与均值，PARTIAL/ESTIMATE 日只计数、不插零。</p>
 */
public enum IntakeCompleteness {
    /** 当日热量与宏量记录完整，可视为事实。 */
    COMPLETE,
    /** 当日有记录但部分营养缺失，不能按 0 补齐。 */
    PARTIAL,
    /** 当日数值来自估算（AI/粗估），未确认前不作为事实。 */
    ESTIMATE
}
