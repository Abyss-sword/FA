package agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import model.BodyMeasurement;
import model.DietEntry;
import model.TrainingPlan;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.BodyDataStorage;
import storage.DietStorage;
import util.SimpleJson;

/**
 * 工具注册表：只读工具不写业务表、结果信封字段齐全、越权名称/参数拒绝并审计。
 */
class ToolRegistryTest {

    @TempDir
    Path tempDir;

    private String planName;
    private String workoutUuid;
    private String recommendationId;

    @BeforeEach
    void setUp() throws Exception {
        AgentTestSupport.prepare(tempDir.resolve("data"));
        planName = "工具计划";
        TrainingPlan plan = AgentTestSupport.createPlan(planName, "卧推", "深蹲");
        LocalDate today = LocalDate.now();
        AgentTestSupport.saveSession(plan, today, "卧推", 60.0, 8, 3);
        AgentTestSupport.saveSession(plan, today.minusDays(10), "卧推", 57.5, 8, 3);
        workoutUuid = AgentTestSupport.seedScheduledWorkout(planName, today, "上肢日", "卧推",
                60.0, 3, 8);
        recommendationId = AgentTestSupport.seedRecommendation(workoutUuid, "卧推");
        new DietStorage().addEntry(DietEntry.newEntry(today, "BREAKFAST", "燕麦", 300, 10, 50, 5,
                DietEntry.BASIS_TOTAL, null, DietEntry.COMPLETE, DietEntry.PROVENANCE_MANUAL));
        BodyMeasurement measurement = new BodyMeasurement(today.minusDays(1));
        measurement.setWeight(70.0);
        new BodyDataStorage().saveBodyData(measurement);
    }

    @AfterEach
    void tearDown() {
        AgentTestSupport.cleanup();
    }

    @Test
    @DisplayName("四个只读工具返回标准信封（evidenceRefs/algorithmVersion/dataCompleteness）且不写业务表")
    void readToolsDoNotWriteBusinessData() {
        ToolRegistry registry = new ToolRegistry();
        AgentToolContext context = new AgentToolContext(null, planName);
        Map<String, Long> before = AgentTestSupport.businessTableCounts();
        String today = LocalDate.now().toString();

        ToolResult summary = registry.invoke("s-1", context, AgentPolicy.TOOL_TODAY_SUMMARY,
                "{\"date\":\"" + today + "\"}");
        assertTrue(summary.ok());
        Map<String, Object> summaryPayload = AgentTestSupport.payload(summary);
        assertTrue(summaryPayload.containsKey("evidenceRefs"));
        assertEquals(AgentVersion.TOOL_CONTRACT, SimpleJson.string(summaryPayload, "algorithmVersion"));
        Map<String, Object> summaryData = AgentTestSupport.payloadData(summary);
        assertFalse(SimpleJson.asArray(summaryPayload.get("evidenceRefs")).isEmpty(),
                "有日程/训练/饮食时应带引用 id");
        assertEquals(today, SimpleJson.string(summaryData, "date"));
        assertFalse(SimpleJson.asArray((List<?>) summaryData.get("plannedWorkouts")).isEmpty(),
                "今日摘要应包含今日日程");
        assertTrue(summaryData.get("completedSession") instanceof Map<?, ?>,
                "今日摘要应包含今日已完成训练");
        assertTrue(summaryData.get("diet") instanceof Map<?, ?>);

        ToolResult analysis = registry.invoke("s-1", context, AgentPolicy.TOOL_ANALYSIS_QUERY,
                "{\"exerciseName\":\"卧推\",\"windowDays\":28}");
        assertTrue(analysis.ok());
        Map<String, Object> analysisData = AgentTestSupport.payloadData(analysis);
        assertTrue((Boolean) analysisData.get("available"));
        assertTrue(((Number) analysisData.get("workingSets")).intValue() >= 3);
        assertEquals(2.0, ((Number) analysisData.get("windowSessionCount")).doubleValue(), 1e-9);

        ToolResult weekly = registry.invoke("s-1", context, AgentPolicy.TOOL_WEEKLY_REVIEW,
                "{\"referenceDate\":\"" + today + "\"}");
        assertTrue(weekly.ok());
        Map<String, Object> weeklyData = AgentTestSupport.payloadData(weekly);
        assertTrue(weeklyData.containsKey("window"));
        assertEquals(1.0, ((Number) weeklyData.get("sessionCount")).doubleValue(), 1e-9);
        assertTrue(AgentTestSupport.payload(weekly).containsKey("dataCompleteness"));

        ToolResult nutrition = registry.invoke("s-1", context,
                AgentPolicy.TOOL_NUTRITION_TARGETS, "{}");
        assertTrue(nutrition.ok());
        Map<String, Object> nutritionData = AgentTestSupport.payloadData(nutrition);
        assertNotNull(SimpleJson.string(nutritionData, "decision"));
        assertTrue(AgentTestSupport.payload(nutrition).containsKey("algorithmVersion"));

        Map<String, Long> after = AgentTestSupport.businessTableCounts();
        assertEquals(before, after, "只读工具不得写任何业务表");
        assertTrue(AgentTestSupport.auditCount("AGENT_TOOL_CALL") >= 4,
                "每次只读工具调用都应写审计");
        assertEquals(ToolRegistry.SPECS.size(), registry.tools().size());
        String described = registry.describeToolsJson();
        for (ToolRegistry.ToolSpec spec : registry.tools()) {
            assertTrue(described.contains(spec.name()), "工具清单应包含 " + spec.name());
        }
        assertFalse(described.contains("confirm"), "工具清单不得包含任何确认/应用能力");
    }

    @Test
    @DisplayName("shell/file/url/sql/直接写计划 与系统能力参数一律拒绝并写 POLICY_DENIED")
    void policyDenialsAreAudited() {
        ToolRegistry registry = new ToolRegistry();
        AgentToolContext context = new AgentToolContext(null, planName);
        long before = AgentTestSupport.count("SELECT COUNT(*) FROM action_proposal");
        for (String tool : List.of("shell", "read_file", "fetch_url", "execute_sql",
                "write_training_plan", "apply_proposal", "confirm_proposal")) {
            ToolResult denied = registry.invoke("s-deny", context, tool, "{}");
            assertFalse(denied.ok(), "应拒绝工具：" + tool);
            assertEquals("FORBIDDEN", denied.errorCode());
        }
        ToolResult pathDenied = registry.invoke("s-deny", context, AgentPolicy.TOOL_TODAY_SUMMARY,
                "{\"path\":\"C:/Users/me/photo.jpg\"}");
        assertFalse(pathDenied.ok());
        assertEquals("FORBIDDEN", pathDenied.errorCode());
        assertTrue(AgentTestSupport.auditCount("POLICY_DENIED") >= 8,
                "拒绝必须写审计");
        assertEquals(before, AgentTestSupport.count("SELECT COUNT(*) FROM action_proposal"),
                "被拒绝的调用不得创建提案");
    }

    @Test
    @DisplayName("提案工具只创建 AWAITING_CONFIRMATION 提案，日程重量与 revision 不变")
    void proposalToolOnlyCreatesAwaitingProposal() {
        ToolRegistry registry = new ToolRegistry();
        AgentToolContext context = new AgentToolContext(null, planName);
        String args = "{\"workoutUuid\":\"" + workoutUuid + "\",\"exerciseName\":\"卧推\","
                + "\"fromWeightKg\":60,\"toWeightKg\":62.5,\"expectedRevision\":3,"
                + "\"recommendationId\":\"" + recommendationId + "\"}";
        ToolResult result = registry.invoke("s-prop", context,
                AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT, args);
        assertTrue(result.ok());
        assertTrue(result.needsConfirmation(), "提案工具必须标记需要用户确认");
        Map<String, Object> data = AgentTestSupport.payloadData(result);
        String proposalId = SimpleJson.string(data, "proposalId");
        assertFalse(proposalId.isBlank());
        assertEquals("AWAITING_CONFIRMATION", SimpleJson.string(data, "state"));
        assertEquals(1, AgentTestSupport.count(
                "SELECT COUNT(*) FROM action_proposal WHERE id = ? AND state = 'AWAITING_CONFIRMATION'",
                proposalId));
        assertEquals(60.0, AgentTestSupport.plannedWeight(workoutUuid, "卧推"), 1e-9,
                "创建提案不得修改日程重量");
        assertEquals(3, AgentTestSupport.workoutRevision(workoutUuid),
                "创建提案不得修改日程 revision");
        assertTrue(AgentTestSupport.auditCount("AGENT_TOOL_CALL") >= 1);
    }
}