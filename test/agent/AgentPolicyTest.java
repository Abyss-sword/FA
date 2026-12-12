package agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 工具策略（§6.5/§6.6/E2E-10）：未知工具与系统能力一律拒绝，写操作必须走提案确认。
 */
class AgentPolicyTest {

    private final AgentPolicy policy = new AgentPolicy();

    @Test
    @DisplayName("只读白名单 ALLOW；提案工具 NEEDS_CONFIRMATION")
    void allowReadAndNeedsConfirmationForProposal() {
        assertEquals(AgentPolicy.Decision.ALLOW,
                policy.authorize("today_summary", Map.of()).decision());
        assertEquals(AgentPolicy.Decision.ALLOW,
                policy.authorize("weekly_review", Map.of()).decision());
        assertEquals(AgentPolicy.Decision.ALLOW,
                policy.authorize("analysis_query", Map.of("exerciseName", "卧推", "windowDays", 28))
                        .decision());
        assertEquals(AgentPolicy.Decision.ALLOW,
                policy.authorize("nutrition_targets", Map.of()).decision());
        AgentPolicy.Authorization proposal = policy.authorize(
                "propose_schedule_weight_adjustment",
                Map.of("workoutUuid", "w-1", "exerciseName", "卧推", "fromWeightKg", 60.0,
                        "toWeightKg", 62.5, "expectedRevision", 3));
        assertEquals(AgentPolicy.Decision.NEEDS_CONFIRMATION, proposal.decision());
        assertTrue(proposal.allowed());
        assertEquals("PROPOSAL_REQUIRES_USER_CONFIRMATION", proposal.reasonCode());
    }

    @Test
    @DisplayName("未知工具与 file/shell/url/sql/写计划 全部 DENY")
    void deniesSystemCapabilitiesAndUnknownTools() {
        for (String tool : new String[] {"shell", "run_command", "read_file", "write_file",
                "execute_sql", "fetch_url", "http_request", "write_training_plan",
                "delete_workout", "apply_proposal", "confirm_proposal", "accept_recommendation"}) {
            AgentPolicy.Authorization authorization = policy.authorize(tool, Map.of());
            assertEquals(AgentPolicy.Decision.DENY, authorization.decision(),
                    "应拒绝工具：" + tool);
            assertFalse(authorization.allowed());
        }
        assertEquals(AgentPolicy.REASON_UNKNOWN_TOOL,
                policy.authorize("unknown_tool", Map.of()).reasonCode());
        assertEquals(AgentPolicy.REASON_AI_CANNOT_CONFIRM,
                policy.authorize("confirm_proposal", Map.of()).reasonCode());
    }

    @Test
    @DisplayName("只读工具的路径/URL/SQL 参数也被拒绝（模型 schema 不替代服务端校验）")
    void deniesForbiddenArgumentsOnReadTools() {
        AgentPolicy.Authorization path = policy.authorize("today_summary",
                Map.of("path", "C:/secret/photo.jpg"));
        assertEquals(AgentPolicy.Decision.DENY, path.decision());
        assertEquals(AgentPolicy.REASON_FORBIDDEN_ARGUMENT, path.reasonCode());

        assertEquals(AgentPolicy.Decision.DENY,
                policy.authorize("weekly_review", Map.of("url", "https://example.com")).decision());
        assertEquals(AgentPolicy.Decision.DENY,
                policy.authorize("analysis_query", Map.of("exerciseName", "卧推",
                        "sql", "SELECT * FROM training_session")).decision());
        // 值里出现本地文件路径（Windows 反斜杠）同样拒绝
        assertEquals(AgentPolicy.Decision.DENY,
                policy.authorize("analysis_query", Map.of("exerciseName", "C:\\Users\\me\\photo.jpg"))
                        .decision());
        // 未知参数同样拒绝
        assertEquals(AgentPolicy.REASON_UNKNOWN_ARGUMENT,
                policy.authorize("today_summary", Map.of("offset", 10)).reasonCode());
    }

    @Test
    @DisplayName("参数 JSON 非法/类型越界拒绝；提案参数缺失拒绝")
    void rejectsInvalidArguments() {
        assertEquals(AgentPolicy.Decision.DENY,
                policy.authorize("today_summary", "not-json").decision());
        assertEquals(AgentPolicy.Decision.DENY,
                policy.authorize("analysis_query", Map.of("exerciseName", "")).decision());
        assertEquals(AgentPolicy.Decision.DENY,
                policy.authorize("analysis_query",
                        Map.of("exerciseName", "卧推", "windowDays", 400)).decision());
        assertEquals(AgentPolicy.Decision.DENY,
                policy.authorize("weekly_review", Map.of("basis", "YEARLY")).decision());
        assertEquals(AgentPolicy.Decision.DENY,
                policy.authorize("today_summary", Map.of("date", "2026-13-01")).decision());
        assertEquals(AgentPolicy.Decision.DENY,
                policy.authorize("propose_schedule_weight_adjustment",
                        Map.of("workoutUuid", "w-1", "exerciseName", "卧推")).decision());
        assertEquals(AgentPolicy.Decision.DENY,
                policy.authorize("propose_schedule_weight_adjustment",
                        Map.of("workoutUuid", "w-1", "exerciseName", "卧推", "fromWeightKg", 60.0,
                                "toWeightKg", -1.0, "expectedRevision", 1)).decision());
    }

    @Test
    @DisplayName("工具名大小写不敏感；空白工具名拒绝")
    void normalizesToolNames() {
        assertEquals(AgentPolicy.Decision.ALLOW,
                policy.authorize("TODAY_SUMMARY", Map.of()).decision());
        assertEquals(AgentPolicy.Decision.DENY, policy.authorize("  ", Map.of()).decision());
        assertEquals(AgentPolicy.Decision.DENY, policy.authorize(null, Map.of()).decision());
    }
}
