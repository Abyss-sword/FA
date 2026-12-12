package agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.TrainingSessionStorage;
import util.SimpleJson;

/**
 * today_summary 聚合同日全部会话：completedSession 兼容字段 + sessions 数组 + 完整证据。
 */
class AgentTodaySummaryAggregationTest {

    @TempDir
    Path tempDir;

    private String planName;
    private LocalDate date;

    @BeforeEach
    void setUp() throws Exception {
        AgentTestSupport.prepare(tempDir.resolve("data"));
        TrainingPlan plan = AgentTestSupport.createPlan("今日聚合计划", "卧推", "深蹲");
        planName = plan.getName();
        date = LocalDate.now();

        // 同日不同来源：一条来源日程会话 + 一条自由训练会话，必须各自独立聚合。
        TrainingSession scheduled = new TrainingSession(date, "日程 A");
        scheduled.setClientId("client-scheduled");
        scheduled.setSourceWorkoutUuid("workout-a");
        scheduled.setSourcePrescriptionRevision(1);
        scheduled.setSourcePlannedDate(date);
        scheduled.addRecord(new TrainingRecord(plan.getExerciseByName("卧推"), 60.0, 8, 2, 8, 0));
        new TrainingSessionStorage().saveSession(plan, scheduled);

        TrainingSession free = new TrainingSession(date, "自由训练");
        free.setClientId("client-free");
        free.addRecord(new TrainingRecord(plan.getExerciseByName("深蹲"), 100.0, 5, 1, 8, 0));
        new TrainingSessionStorage().saveSessionIdempotent(plan, free);
    }

    @AfterEach
    void tearDown() {
        AgentTestSupport.cleanup();
    }

    @Test
    @DisplayName("today_summary 聚合同日全部会话，sessions/workingSets/volume 与证据完整")
    void aggregatesAllSessionsOnDate() {
        AgentDataGrant grant = AgentDataGrant.explicit(Set.of(AgentPolicy.TOOL_TODAY_SUMMARY),
                date.minusDays(7), date.plusDays(1), 100, false, false);
        AgentToolContext context = new AgentToolContext(null, planName, grant);
        ToolResult result = new ToolRegistry().invoke("s-today", context,
                AgentPolicy.TOOL_TODAY_SUMMARY, "{\"date\":\"" + date + "\"}");
        assertTrue(result.ok(), result.payloadJson());
        // 有 grant 的调用必须通过 AgentDataGrant.validateResult / AgentOutputSchema 校验。
        assertNull(grant.validateResult(AgentPolicy.TOOL_TODAY_SUMMARY, result.payloadJson()));

        Map<String, Object> data = AgentTestSupport.payloadData(result);
        assertEquals(date.toString(), SimpleJson.string(data, "date"));
        assertTrue(data.get("completedSession") instanceof Map<?, ?>,
                "completedSession 兼容字段必须保留");

        List<Object> sessions = SimpleJson.asArray(data.get("sessions"));
        assertEquals(2, sessions.size(), "同一天两条会话都必须出现在 sessions 数组");

        List<String> titles = new ArrayList<>();
        double workingSets = 0;
        double volumeKg = 0;
        double records = 0;
        for (Object raw : sessions) {
            Map<String, Object> item = SimpleJson.asObject(raw);
            assertEquals(date.toString(), SimpleJson.string(item, "date"));
            titles.add(SimpleJson.string(item, "title"));
            workingSets += ((Number) item.get("workingSets")).doubleValue();
            volumeKg += ((Number) item.get("volumeKg")).doubleValue();
            records += ((Number) item.get("records")).doubleValue();
        }
        assertEquals(List.of("日程 A", "自由训练"), titles, "sessions 按入库顺序（id/时间稳定）排列");
        assertEquals(3.0, workingSets, 1e-9, "2 组 + 1 组工作组汇总");
        assertEquals(1460.0, volumeKg, 1e-9, "960 kg + 500 kg 训练量汇总");
        assertEquals(2.0, records, 1e-9);

        Map<String, Object> first = SimpleJson.asObject(sessions.get(0));
        Map<String, Object> completedSession = SimpleJson.asObject(data.get("completedSession"));
        assertEquals(SimpleJson.string(first, "title"), SimpleJson.string(completedSession, "title"),
                "completedSession 取第一条会话，兼容旧消费者");

        List<Object> refs = SimpleJson.asArray(AgentTestSupport.payload(result).get("evidenceRefs"));
        assertTrue(refs.contains("session:client-scheduled"), "证据必须覆盖来源日程会话");
        assertTrue(refs.contains("session:client-free"), "证据必须覆盖自由训练会话");
    }
}
