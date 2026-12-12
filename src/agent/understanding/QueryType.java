package agent.understanding;

/** 用户问题的时间语义类型。 */
public enum QueryType {
    /** 明确时间区间（最近 14 天、上周、上个月……）。 */
    INTERVAL,
    /** 事件查询（上次训练、最近一次饮食……），不应被压缩成固定窗口。 */
    EVENT,
    /** 比较查询（比上周多几次、和上月相比……）。 */
    COMPARISON,
    /** 没有可识别的时间语义（保持未知，不强行生成参数）。 */
    UNKNOWN
}
