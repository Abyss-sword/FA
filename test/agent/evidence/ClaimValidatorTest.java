package agent.evidence;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 结构化 Claim 校验：工具/字段/数值/证据缺一不可。 */
class ClaimValidatorTest {

    private static Map<String, Map<String, Object>> payload(Object returned, boolean ok) {
        return Map.of("training_history", Map.of(
                "ok", ok,
                "data", Map.of("available", true, "returned", returned)));
    }

    @Test
    @DisplayName("工具字段与证据都存在时通过")
    void verifiesClaim() {
        ClaimCheck check = ClaimValidator.validate(
                StructuredClaim.number("c1", "training_history", "returned", 4, 0, "session:"),
                payload(4, true), Set.of("session:1", "session:2"));
        assertEquals(ClaimCheck.Status.VERIFIED, check.status());
        assertEquals(4, ((Number) check.actualValue()).intValue());
        assertEquals(java.util.Set.of("session:1", "session:2"),
                new java.util.HashSet<>(check.matchedEvidence()));
    }

    @Test
    @DisplayName("数值不一致失败")
    void rejectsWrongValue() {
        ClaimCheck check = ClaimValidator.validate(
                StructuredClaim.number("c1", "training_history", "returned", 5, 0, "session:"),
                payload(4, true), Set.of("session:1"));
        assertEquals(ClaimCheck.Status.VALUE_MISMATCH, check.status());
    }

    @Test
    @DisplayName("工具未调用/执行失败/字段缺失分别报错")
    void reportsMissingToolFailedToolAndField() {
        assertEquals(ClaimCheck.Status.MISSING_TOOL, ClaimValidator.validate(
                StructuredClaim.number("c1", "training_history", "returned", 4, 0, "session:"),
                Map.of(), Set.of()).status());
        assertEquals(ClaimCheck.Status.TOOL_FAILED, ClaimValidator.validate(
                StructuredClaim.number("c1", "training_history", "returned", 4, 0, "session:"),
                payload(4, false), Set.of("session:1")).status());
        assertEquals(ClaimCheck.Status.MISSING_FIELD, ClaimValidator.validate(
                StructuredClaim.number("c1", "training_history", "sessions.length", 4, 0, "session:"),
                payload(4, true), Set.of("session:1")).status());
    }

    @Test
    @DisplayName("没有运行内证据时失败，除非声明 allowNoEvidence")
    void requiresEvidence() {
        ClaimCheck missing = ClaimValidator.validate(
                StructuredClaim.number("c1", "training_history", "returned", 4, 0, "session:"),
                payload(4, true), Set.of());
        assertEquals(ClaimCheck.Status.MISSING_EVIDENCE, missing.status());

        ClaimCheck allowed = ClaimValidator.validate(
                new StructuredClaim("c2", "training_history", "returned", 4, 0.0,
                        List.of(), null, true),
                payload(4, true), Set.of());
        assertEquals(ClaimCheck.Status.VERIFIED, allowed.status());
        assertTrue(allowed.matchedEvidence().isEmpty());
    }

    @Test
    @DisplayName("类型不一致失败；字符串按字面比较")
    void typeMismatchAndStringEquality() {
        assertEquals(ClaimCheck.Status.TYPE_MISMATCH, ClaimValidator.validate(
                new StructuredClaim("c1", "training_history", "returned", "4", 0.0,
                        List.of(), "session:", false),
                payload(4, true), Set.of("session:1")).status());

        Map<String, Map<String, Object>> profile = Map.of("profile_summary",
                Map.of("ok", true, "data", Map.of("goal", "MUSCLE_GAIN")));
        assertEquals(ClaimCheck.Status.VERIFIED, ClaimValidator.validate(
                new StructuredClaim("c2", "profile_summary", "goal", "MUSCLE_GAIN", null,
                        List.of(), null, true),
                profile, Set.of()).status());
    }
}
