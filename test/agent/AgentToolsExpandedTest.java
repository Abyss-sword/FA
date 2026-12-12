package agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Map;
import application.profile.FitnessProfile;
import application.profile.FitnessProfileStore;
import intelligence.nutrition.ActivityLevel;
import intelligence.nutrition.NutritionGoal;
import intelligence.nutrition.Sex;
import model.BodyMeasurement;
import model.DietEntry;
import model.TrainingPlan;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import service.PlannedWorkoutStore;
import storage.BodyDataStorage;
import storage.DietStorage;
import util.SimpleJson;

/** M4.5 第三批：新增只读工具（训练历史/肌群剂量/饮食/身体/日程）的 Schema、证据与只读性。 */
class AgentToolsExpandedTest {

    @TempDir
    Path tempDir;

    private String planName;
    private AgentToolContext context;

    @BeforeEach
    void setUp() throws Exception {
        AgentTestSupport.prepare(tempDir.resolve("data"));
        TrainingPlan plan = AgentTestSupport.createPlan("扩展工具计划", "卧推", "深蹲");
        planName = plan.getName();
        context = new AgentToolContext(null, planName);
        LocalDate today = LocalDate.now();
        AgentTestSupport.saveSession(plan, today.minusDays(1), "卧推", 60, 8, 3);
        AgentTestSupport.saveSession(plan, today.minusDays(2), "深蹲", 100, 5, 3);
        AgentTestSupport.seedScheduledWorkout(planName, today.plusDays(1), "推力日",
                "卧推", 60, 3, 8);
        new DietStorage().addEntry(new DietEntry(0, today.minusDays(1), "breakfast", "燕麦",
                300, 10, 50, 5, DietEntry.BASIS_TOTAL, null, DietEntry.COMPLETE,
                DietEntry.PROVENANCE_MANUAL));
        BodyMeasurement body = new BodyMeasurement(today.minusDays(1));
        body.setWeight(70.5);
        body.setBodyFatPercentage(18.0);
        body.setWaistCircumference(80.0);
        new BodyDataStorage().saveBodyData(body);
    }

    @AfterEach
    void tearDown() {
        AgentTestSupport.cleanup();
    }

    private ToolResult invoke(String tool, String args) {
        return new ToolRegistry().invoke("s-expand", context, tool, args);
    }

    @Test
    @DisplayName("训练历史/肌群剂量/饮食/身体/日程查询返回证据且不写业务表")
    void readToolsReturnEvidenceWithoutWrites() {
        new MemoryService().remember(null, MemoryService.Category.PREFERENCE,
                "weight.unit", "kg", "user", MemoryService.Confidence.USER_CONFIRMED);
        Map<String, Long> before = AgentTestSupport.businessTableCounts();

        ToolResult history = invoke(AgentPolicy.TOOL_TRAINING_HISTORY, "{\"limit\":5}");
        assertTrue(history.ok(), history.payloadJson());
        Map<String, Object> historyData = AgentTestSupport.payloadData(history);
        assertEquals(2.0, ((Number) historyData.get("returned")).doubleValue(), 1e-9);
        assertTrue(AgentTestSupport.payload(history).get("evidenceRefs") instanceof java.util.List);

        ToolResult muscle = invoke(AgentPolicy.TOOL_MUSCLE_VOLUME,
                "{\"windowDays\":28}");
        assertTrue(muscle.ok(), muscle.payloadJson());
        assertTrue(AgentTestSupport.payloadData(muscle).get("groups") instanceof java.util.List);
        assertEquals(2.0, ((Number) AgentTestSupport.payloadData(muscle)
                .get("sessionCount")).doubleValue(), 1e-9);

        ToolResult diet = invoke(AgentPolicy.TOOL_DIET_SUMMARY, "{}");
        assertTrue(diet.ok(), diet.payloadJson());
        assertEquals(1.0, ((Number) AgentTestSupport.payloadData(diet)
                .get("recordedDays")).doubleValue(), 1e-9);
        assertEquals(1.0, ((Number) AgentTestSupport.payloadData(diet)
                .get("completeDays")).doubleValue(), 1e-9);

        ToolResult body = invoke(AgentPolicy.TOOL_BODY_METRICS, "{}");
        assertTrue(body.ok(), body.payloadJson());
        assertEquals(1.0, ((Number) AgentTestSupport.payloadData(body)
                .get("count")).doubleValue(), 1e-9);

        ToolResult schedule = invoke(AgentPolicy.TOOL_SCHEDULE_QUERY,
                "{\"from\":\"" + LocalDate.now() + "\",\"to\":\""
                        + LocalDate.now().plusDays(7) + "\"}");
        assertTrue(schedule.ok(), schedule.payloadJson());
        assertEquals(1.0, ((Number) AgentTestSupport.payloadData(schedule)
                .get("count")).doubleValue(), 1e-9);

        FitnessProfileStore.save(FitnessProfile.of(30, Sex.MALE, 178.0,
                NutritionGoal.MUSCLE_GAIN, ActivityLevel.MODERATE, null,
                FitnessProfileStore.EXPERIENCE_INTERMEDIATE, 4, false, false, false));
        ToolResult profileResult = invoke(AgentPolicy.TOOL_PROFILE_SUMMARY, "{}");
        assertTrue(profileResult.ok(), profileResult.payloadJson());
        Map<String, Object> profileData = AgentTestSupport.payloadData(profileResult);
        assertTrue(Boolean.TRUE.equals(profileData.get("available")));
        assertEquals("MUSCLE_GAIN", profileData.get("goal"));
        assertEquals(4.0, ((Number) profileData.get("daysPerWeek")).doubleValue(), 1e-9);

        ToolResult memoryResult = invoke(AgentPolicy.TOOL_MEMORY_SEARCH,
                "{\"query\":\"kg\"}");
        assertTrue(memoryResult.ok(), memoryResult.payloadJson());
        assertEquals(1.0, ((Number) AgentTestSupport.payloadData(memoryResult)
                .get("count")).doubleValue(), 1e-9);

        Map<String, Long> after = AgentTestSupport.businessTableCounts();
        assertEquals(before, after, "新增只读工具不得写业务表");
        assertTrue(AgentTestSupport.auditCount("AGENT_TOOL_CALL") >= 5);
        assertEquals(14, ToolRegistry.SPECS.size());
    }

    @Test
    @DisplayName("新增工具参数越界/未知字段/日期倒置被拒绝")
    void policyRejectsInvalidArgs() {
        AgentPolicy policy = new AgentPolicy();
        assertFalse(policy.authorize(AgentPolicy.TOOL_TRAINING_HISTORY,
                Map.of("limit", 0)).allowed());
        assertFalse(policy.authorize(AgentPolicy.TOOL_TRAINING_HISTORY,
                Map.of("from", "2026-12-01", "to", "2026-11-01")).allowed());
        assertFalse(policy.authorize(AgentPolicy.TOOL_MUSCLE_VOLUME,
                Map.of("windowDays", 999)).allowed());
        assertFalse(policy.authorize(AgentPolicy.TOOL_DIET_SUMMARY,
                Map.of("sql", "DROP TABLE diet_entry")).allowed());
        assertFalse(policy.authorize(AgentPolicy.TOOL_BODY_METRICS,
                Map.of("from", "not-a-date")).allowed());
        assertFalse(policy.authorize(AgentPolicy.TOOL_MEMORY_SEARCH,
                Map.of("limit", 999)).allowed());
        assertFalse(policy.authorize(AgentPolicy.TOOL_MEMORY_SEARCH,
                Map.of("category", "UNKNOWN")).allowed());
        assertTrue(policy.authorize(AgentPolicy.TOOL_SCHEDULE_QUERY,
                Map.of("from", "2026-11-01", "to", "2026-11-30")).allowed());
    }
}