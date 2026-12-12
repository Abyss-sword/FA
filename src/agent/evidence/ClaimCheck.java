package agent.evidence;

import java.util.List;

/** 一条结构化断言的校验结果。 */
public record ClaimCheck(Status status, Object actualValue, Object expectedValue,
                         List<String> matchedEvidence, String reason) {

    public enum Status {
        /** 工具结果、字段、数值、证据全部满足。 */
        VERIFIED,
        /** 工具没有被调用/没有结果。 */
        MISSING_TOOL,
        /** 工具执行失败。 */
        TOOL_FAILED,
        /** 工具结果里没有该字段。 */
        MISSING_FIELD,
        /** 值不一致。 */
        VALUE_MISMATCH,
        /** 类型不一致（数值 vs 文本）。 */
        TYPE_MISMATCH,
        /** 缺少证据或证据不在声明工具的结果中。 */
        MISSING_EVIDENCE,
        /** 证据在本次运行中存在，但无法解析到实际数据库记录。 */
        EVIDENCE_NOT_FOUND
    }

    public ClaimCheck {
        matchedEvidence = matchedEvidence == null ? List.of() : List.copyOf(matchedEvidence);
        reason = reason == null ? "" : reason;
    }

    public boolean verified() {
        return status == Status.VERIFIED;
    }
}
