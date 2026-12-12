package agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import model.TrainingPlan;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.SimpleJson;

/**
 * AG-02 提案闭环：工具只产生待确认提案；用户确认后才由 ProposalService 单事务应用。
 */
class AgentProposalFlowTest {

    @TempDir
    Path tempDir;

    private AgentGateway gateway;
    private String workoutUuid;
    private String recommendationId;

    @BeforeEach
    void setUp() throws Exception {
        AgentTestSupport.prepare(tempDir.resolve("data"));
        TrainingPlan plan = AgentTestSupport.createPlan("提案计划", "卧推");
        workoutUuid = AgentTestSupport.seedScheduledWorkout("提案计划", LocalDate.now(), "上肢日",
                "卧推", 60.0, 3, 8);
        recommendationId = AgentTestSupport.seedRecommendation(workoutUuid, "卧推");
    }

    @AfterEach
    void tearDown() {
        if (gateway != null) {
            gateway.close();
            gateway = null;
        }
        AgentTestSupport.cleanup();
    }

    @Test
    @DisplayName("提案事件 + AWAITING_CONFIRMATION 不改日程；用户确认后重量/ revision 更新并审计")
    void proposalRequiresUserConfirmationThenApplies() {
        List<ToolResult> toolResults = new ArrayList<>();
        AgentTestSupport.ScriptedRuntime runtime = new AgentTestSupport.ScriptedRuntime((sessionId, sink, executor) -> {
            ToolResult result = executor.invoke(sessionId,
                    AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT, proposalArgs(60.0, 62.5, 3));
            toolResults.add(result);
            sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.TOOL_RESULT, "",
                    AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT, result.toJson()));
            sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.DONE, ""));
        });
        ToolRegistry registry = new ToolRegistry();
        gateway = new AgentGateway(runtime, registry, Runnable::run);
        List<AgentEvent> events = new ArrayList<>();
        gateway.addListener(events::add);
        gateway.submit(AgentRequest.of(null, "帮我把卧推加到 62.5kg")
                .withPlanName("提案计划"));

        assertEquals(1, toolResults.size());
        assertTrue(toolResults.get(0).ok());
        assertTrue(toolResults.get(0).needsConfirmation());
        AgentEvent proposalEvent = events.stream()
                .filter(event -> event.type() == AgentEvent.Type.PROPOSAL)
                .findFirst().orElseThrow(() -> new AssertionError("应发出 PROPOSAL 事件"));
        Map<String, Object> eventPayload = SimpleJson.asObject(
                SimpleJson.parse(proposalEvent.payloadJson()));
        String proposalId = SimpleJson.string(eventPayload, "proposalId");
        assertFalse(proposalId.isBlank());

        assertEquals(1, AgentTestSupport.count(
                "SELECT COUNT(*) FROM action_proposal WHERE id = ? AND state = 'AWAITING_CONFIRMATION'",
                proposalId));
        assertEquals(60.0, AgentTestSupport.plannedWeight(workoutUuid, "卧推"), 1e-9,
                "用户确认前不得修改日程");
        assertEquals(3, AgentTestSupport.workoutRevision(workoutUuid));

        ProposalServiceResult applied = new ProposalServiceResult(
                gateway.confirmProposal(proposalId));
        assertEquals(4, applied.newRevision());
        assertEquals(62.5, AgentTestSupport.plannedWeight(workoutUuid, "卧推"), 1e-9);
        assertEquals(4, AgentTestSupport.workoutRevision(workoutUuid));
        assertEquals(1, AgentTestSupport.count(
                "SELECT COUNT(*) FROM action_proposal WHERE id = ? AND state = 'APPLIED'", proposalId));
        assertTrue(AgentTestSupport.auditCount("AGENT_PROPOSAL_CONFIRM") >= 1);
        assertTrue(AgentTestSupport.auditCount("APPLY_PROPOSAL") >= 1,
                "ProposalService 应用时也应写业务审计");

        // 幂等：重复确认返回同一 revision，不重复递增
        assertEquals(4, gateway.confirmProposal(proposalId).newRevision());
        assertEquals(4, AgentTestSupport.workoutRevision(workoutUuid));
    }

    @Test
    @DisplayName("用户拒绝提案：日程不变、提案 REJECTED 并审计")
    void rejectKeepsScheduleUnchanged() {
        ToolRegistry registry = new ToolRegistry();
        AgentToolContext context = new AgentToolContext(null, "提案计划");
        ToolResult created = registry.invoke("s-reject", context,
                AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT, proposalArgs(60.0, 62.5, 3));
        assertTrue(created.ok());
        Map<String, Object> data = AgentTestSupport.payloadData(created);
        String proposalId = SimpleJson.string(data, "proposalId");

        gateway = new AgentGateway(new LegacyOfflineRuntime(registry), registry, Runnable::run);
        gateway.rejectProposal(proposalId);

        assertEquals(1, AgentTestSupport.count(
                "SELECT COUNT(*) FROM action_proposal WHERE id = ? AND state = 'REJECTED'", proposalId));
        assertEquals(60.0, AgentTestSupport.plannedWeight(workoutUuid, "卧推"), 1e-9);
        assertEquals(3, AgentTestSupport.workoutRevision(workoutUuid));
        assertTrue(AgentTestSupport.auditCount("AGENT_PROPOSAL_REJECT") >= 1);
    }

    @Test
    @DisplayName("AI 不能自我确认：不存在确认类工具，策略拒绝 confirm/apply 名称")
    void agentCannotConfirmItself() {
        ToolRegistry registry = new ToolRegistry();
        assertFalse(registry.tools().stream()
                .anyMatch(spec -> spec.name().contains("confirm") || spec.name().contains("apply")));
        assertEquals(AgentPolicy.Decision.DENY,
                registry.authorize("confirm_proposal", "{\"proposalId\":\"x\"}").decision());
        assertEquals(AgentPolicy.Decision.DENY,
                registry.authorize("apply_proposal", "{}").decision());
    }

    private String proposalArgs(double from, double to, long expectedRevision) {
        return "{\"workoutUuid\":\"" + workoutUuid + "\",\"exerciseName\":\"卧推\","
                + "\"fromWeightKg\":" + from + ",\"toWeightKg\":" + to
                + ",\"expectedRevision\":" + expectedRevision
                + ",\"recommendationId\":\"" + recommendationId + "\"}";
    }

    /** 只取需要的字段，避免测试依赖 ProposalService.AcceptResult 的完整形状。 */
    private record ProposalServiceResult(String proposalId, String workoutUuid, long newRevision) {
        ProposalServiceResult(application.ProposalService.AcceptResult result) {
            this(result.proposalId(), result.workoutUuid(), result.newRevision());
        }
    }
}