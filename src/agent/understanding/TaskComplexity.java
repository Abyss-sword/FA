package agent.understanding;

/** 任务复杂度：用于选择运行时与预算策略，不改变权限。 */
public enum TaskComplexity {
    /** 单一事实/单一工具即可回答。 */
    SIMPLE,
    /** 需要 1–2 个工具或一段明确区间。 */
    STANDARD,
    /** 多意图、比较、歧义或多步推理。 */
    COMPLEX
}
