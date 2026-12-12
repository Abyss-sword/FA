package agent.evidence;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 证据必须来自声明工具自身，不能拿无关工具的同前缀证据。 */
class ClaimEvidenceScopeTest {

    @Test
    @DisplayName("同前缀但来自其它工具的证据不能通过")
    void evidenceMustComeFromClaimTool() {
        Map<String, Map<String, Object>> payloads = Map.of(
                "training_history", Map.of("ok", true,
                        "data", Map.of("returned", 4),
                        "evidenceRefs", List.of("session:2026-12-02")),
                "diet_summary", Map.of("ok", true,
                        "data", Map.of("recordedDays", 14),
                        "evidenceRefs", List.of("diet:2026-12-01")));
        StructuredClaim claim = new StructuredClaim("c1", "training_history", "returned", 4, 0.0,
                List.of(), "diet:", false);
        ClaimCheck check = ClaimValidator.validate(claim, payloads, (EvidenceVerifier) null, null);
        assertEquals(ClaimCheck.Status.MISSING_EVIDENCE, check.status());
        assertFalse(check.verified());
    }

    @Test
    @DisplayName("malformed claims 块显式失败，不当作没有 claim")
    void malformedClaimsAreExplicit() {
        String fence = String.valueOf((char) 96).repeat(3);
        AnswerClaimProtocol.Parsed parsed = AnswerClaimProtocol.parse(
                "结论。\n" + fence + "json\n{bad}\n" + fence);
        assertTrue(parsed.present());
        assertTrue(parsed.malformed());
        AnswerClaimProtocol.Report report = AnswerClaimProtocol.validate(parsed,
                java.util.Map.of(), null, null);
        assertFalse(report.ok());
        assertTrue(report.failures().contains("claims_malformed"));
    }

    @Test
    @DisplayName("声明了 claim 但缺证据/值矛盾时不可绕过")
    void missingEvidenceAndContradiction() {
        String fence = String.valueOf((char) 96).repeat(3);
        String missingEvidence = "结论：4 次。\n" + fence + "json\n"
                + "{\"claims\":[{\"id\":\"c1\",\"tool\":\"training_history\","
                + "\"path\":\"returned\",\"value\":4}]}\n" + fence;
        AnswerClaimProtocol.Parsed missing = AnswerClaimProtocol.parse(missingEvidence);
        java.util.Map<String, java.util.Map<String, Object>> payloads = java.util.Map.of(
                "training_history", java.util.Map.of("ok", true,
                        "data", java.util.Map.of("returned", 4),
                        "evidenceRefs", java.util.List.of("session:2026-12-02")));
        AnswerClaimProtocol.Report missingReport = AnswerClaimProtocol.validate(
                missing, payloads, null, null);
        assertFalse(missingReport.ok());
        assertTrue(missingReport.failures().stream().anyMatch(f -> f.contains("MISSING_EVIDENCE")));

        String contradiction = "结论：4 次。\n" + fence + "json\n"
                + "{\"claims\":[{\"id\":\"c2\",\"tool\":\"training_history\","
                + "\"path\":\"returned\",\"value\":5,\"evidence\":[\"session:2026-12-02\"]}]}"
                + "\n" + fence;
        AnswerClaimProtocol.Report bad = AnswerClaimProtocol.validate(
                AnswerClaimProtocol.parse(contradiction), payloads, null, null);
        assertFalse(bad.ok());
        assertTrue(bad.failures().stream().anyMatch(f -> f.contains("VALUE_MISMATCH")));
    }

    @Test
    @DisplayName("回答 Claim 协议：解析/剥离代码块并检查回答与事实一致")
    void parsesAndValidatesAnswerClaims() {
        String fence = String.valueOf((char) 96).repeat(3);
        String answer = "最近 28 天有 4 次训练。\n\n" + fence + "json\n"
                + "{\"claims\":[{\"id\":\"c1\",\"tool\":\"training_history\","
                + "\"path\":\"returned\",\"value\":4,\"tolerance\":0,"
                + "\"evidence\":[\"session:2026-12-02\"]}]}\n" + fence;
        AnswerClaimProtocol.Parsed parsed = AnswerClaimProtocol.parse(answer);
        assertTrue(parsed.present());
        assertEquals(1, parsed.claims().size());
        assertFalse(parsed.answerText().contains(fence), "展示文本不应保留协议块");

        Map<String, Map<String, Object>> payloads = Map.of("training_history", Map.of(
                "ok", true, "data", Map.of("returned", 4),
                "evidenceRefs", List.of("session:2026-12-02")));
        AnswerClaimProtocol.Report report = AnswerClaimProtocol.validate(parsed, payloads,
                null, null);
        assertTrue(report.ok(), report.failures().toString());
        assertTrue(report.answerConsistent());

        String missing = "最近 28 天训练了若干次。\n\n" + fence + "json\n"
                + "{\"claims\":[{\"id\":\"c1\",\"tool\":\"training_history\","
                + "\"path\":\"returned\",\"value\":4,\"evidence\":[\"session:2026-12-02\"]}]}"
                + "\n" + fence;
        AnswerClaimProtocol.Report inconsistent = AnswerClaimProtocol.validate(
                AnswerClaimProtocol.parse(missing), payloads, null, null);
        assertFalse(inconsistent.ok());
        assertFalse(inconsistent.answerConsistent());
        assertTrue(inconsistent.failures().stream().anyMatch(f -> f.contains("answer_missing_claim_value")));
    }
}
