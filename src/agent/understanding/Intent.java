package agent.understanding;

/** 用户一句话里可识别的业务意图；一个句子可以同时命中多个意图。 */
public enum Intent {
    /** 今日摘要。 */
    TODAY_SUMMARY,
    /** 周报/周小结。 */
    WEEKLY_REVIEW,
    /** 训练历史（次数/记录/上次训练）。 */
    TRAINING_HISTORY,
    /** 单个动作的分析窗口/趋势。 */
    ANALYSIS,
    /** 肌群训练量。 */
    MUSCLE_VOLUME,
    /** 饮食汇总。 */
    DIET,
    /** 身体数据。 */
    BODY,
    /** 训练日程/排期。 */
    SCHEDULE,
    /** 长期记忆/习惯。 */
    MEMORY,
    /** 专业技能。 */
    SKILL,
    /** 待确认提案。 */
    PROPOSAL,
    /** 个人档案。 */
    PROFILE
}
