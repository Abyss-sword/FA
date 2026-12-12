package intelligence;

/**
 * 进阶规则（ALG-02）：每个处方指定一种，优先使用用户显式规则。
 */
public enum ProgressionRule {
    /** 双重渐进：所有工作组达到次数上限且努力程度达标后加重，否则先加次数。 */
    DOUBLE_PROGRESSION("双重渐进"),
    /** 线性加重：固定次数范围全部完成且达标后加重。 */
    LINEAR("线性加重"),
    /** RIR 引导：按实际 RIR 与目标 RIR 的偏差决定加重/维持/复查。 */
    RIR_GUIDED("RIR引导"),
    /** 手动：引擎不自动给加重结论，只提示维持并交由用户/教练决定。 */
    MANUAL("手动");

    private final String description;

    ProgressionRule(String description) {
        this.description = description;
    }

    public String getDescription() {
        return description;
    }
}
