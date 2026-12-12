package agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** M5-0：运行级数据授权映射与参数边界。 */
class AgentDataGrantTest {

    @Test
    @DisplayName("ContextScope 只映射对应只读工具，不隐式开放记忆/附件/任意工具")
    void mapsContextScopeToTools() {
        AgentDataGrant grant = AgentDataGrant.forContextScope(AgentRequest.ContextScope.all(), null);
        assertTrue(grant.allowsTool(AgentPolicy.TOOL_TODAY_SUMMARY));
        assertTrue(grant.allowsTool(AgentPolicy.TOOL_WEEKLY_REVIEW));
        assertTrue(grant.allowsTool(AgentPolicy.TOOL_NUTRITION_TARGETS));
        assertFalse(grant.allowsTool(AgentPolicy.TOOL_MEMORY_SEARCH));
        assertFalse(grant.allowsTool(AgentPolicy.TOOL_RUN_SKILL));
        assertTrue(grant.allowsTool(AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT),
                "提案工具只创建待确认项，不直接写业务数据");
        assertFalse(grant.allowMemory());
        assertFalse(grant.allowAttachments());
        assertNull(grant.validate(AgentPolicy.TOOL_TODAY_SUMMARY, "{}"));
    }

    @Test
    @DisplayName("工具输出 Schema：日期/记录数/证据/未知字段越界被拒绝")
    void rejectsOutOfGrantResults() {
        java.time.LocalDate today = java.time.LocalDate.now();
        AgentDataGrant grant = AgentDataGrant.explicit(java.util.Set.of(AgentPolicy.TOOL_TRAINING_HISTORY),
                today.minusDays(7), today, 10, false, false);
        String valid = "{\"ok\":true,\"tool\":\"training_history\",\"dataCompleteness\":\"PARTIAL\","
                + "\"evidenceRefs\":[\"session:1\"],\"data\":{\"available\":true,\"window\":{\"from\":\""
                + today.minusDays(7) + "\",\"to\":\"" + today + "\"},\"returned\":0,\"sessions\":[],\"note\":\"\"}}";
        assertNull(grant.validateResult(AgentPolicy.TOOL_TRAINING_HISTORY, valid));
        String oldWindow = valid.replace(today.toString(), today.minusDays(8).toString());
        assertNotNull(grant.validateResult(AgentPolicy.TOOL_TRAINING_HISTORY, oldWindow));
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 11; i++) {
            if (i > 0) many.append(',');
            many.append("{}");
        }
        String tooMany = "{\"ok\":true,\"tool\":\"training_history\",\"dataCompleteness\":\"PARTIAL\","
                + "\"evidenceRefs\":[\"session:1\"],\"data\":{\"available\":true,\"sessions\":["
                + many + "]}}";
        assertNotNull(grant.validateResult(AgentPolicy.TOOL_TRAINING_HISTORY, tooMany));
        String noEvidence = valid.replace("[\"session:1\"]", "[]").replace("\"returned\":0", "\"returned\":1");
        assertNotNull(grant.validateResult(AgentPolicy.TOOL_TRAINING_HISTORY, noEvidence));
        String unknown = valid.replace("\"note\":\"\"", "\"note\":\"\",\"secret\":1");
        assertNotNull(grant.validateResult(AgentPolicy.TOOL_TRAINING_HISTORY, unknown));
    }
    @Test
    @DisplayName("日期窗口、记录数、窗口天数和记忆权限越界被拒绝")
    void rejectsOutOfGrantCalls() {
        LocalDate today = LocalDate.now();
        AgentDataGrant grant = AgentDataGrant.explicit(Set.of(AgentPolicy.TOOL_ANALYSIS_QUERY,
                AgentPolicy.TOOL_MEMORY_SEARCH), today.minusDays(30), today, 20, true, true);
        assertEquals("工具未在本次运行授权中：weekly_review",
                grant.validate(AgentPolicy.TOOL_WEEKLY_REVIEW, "{}"));
        assertNotNull(grant.validate(AgentPolicy.TOOL_ANALYSIS_QUERY,
                "{\"from\":\"" + today.minusDays(31) + "\"}"));
        assertNotNull(grant.validate(AgentPolicy.TOOL_ANALYSIS_QUERY, "{\"limit\":21}"));
        assertNotNull(grant.validate(AgentPolicy.TOOL_ANALYSIS_QUERY, "{\"windowDays\":32}"));
        assertNull(grant.validate(AgentPolicy.TOOL_MEMORY_SEARCH, "{}"));
        assertFalse(grant.withMemory(false).allowMemory());
        assertTrue(grant.withAttachments(true).allowAttachments());
    }
}
