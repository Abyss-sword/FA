package agent;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.LocalDate;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** today_summary 输出 Schema：新增 sessions 数组的授权校验（含 20 条上限与兼容字段）。 */
class AgentOutputSchemaTest {

    private static AgentDataGrant grant() {
        LocalDate today = LocalDate.now();
        return AgentDataGrant.explicit(Set.of(AgentPolicy.TOOL_TODAY_SUMMARY),
                today.minusDays(7), today.plusDays(1), 100, false, false);
    }

    private static String payload(String completedSession, String sessions) {
        String date = LocalDate.now().toString();
        return "{\"ok\":true,\"tool\":\"today_summary\",\"asOf\":\"" + date + "\","
                + "\"evidenceRefs\":[\"session:a\"],\"data\":{"
                + "\"date\":\"" + date + "\",\"planName\":\"p\","
                + "\"plannedWorkouts\":[],\"completedSession\":" + completedSession + ","
                + "\"sessions\":" + sessions + ","
                + "\"diet\":{\"recorded\":false},\"latestWeightKg\":null,"
                + "\"latestWeightDate\":null}}";
    }

    @Test
    @DisplayName("today_summary 允许 sessions 数组并保留 completedSession 兼容字段")
    void acceptsSessionsArrayWithLegacyCompletedSession() {
        String date = LocalDate.now().toString();
        String session = "{\"date\":\"" + date + "\",\"title\":\"自由训练\","
                + "\"records\":1,\"workingSets\":2,\"status\":\"COMPLETED\"}";
        assertNull(grant().validateResult(AgentPolicy.TOOL_TODAY_SUMMARY,
                payload("null", "[" + session + "]")));
        assertNull(grant().validateResult(AgentPolicy.TOOL_TODAY_SUMMARY,
                payload(session, "[" + session + "]")));
    }

    @Test
    @DisplayName("today_summary 的 sessions 数组超过 20 条被拒绝")
    void rejectsOversizedSessionsArray() {
        StringBuilder sessions = new StringBuilder("[");
        for (int i = 0; i < 21; i++) {
            if (i > 0) {
                sessions.append(',');
            }
            sessions.append("{\"date\":\"").append(LocalDate.now()).append("\"}");
        }
        sessions.append(']');
        assertNotNull(grant().validateResult(AgentPolicy.TOOL_TODAY_SUMMARY,
                payload("null", sessions.toString())));
    }

    @Test
    @DisplayName("today_summary 仍拒绝未声明字段")
    void rejectsUndeclaredField() {
        String date = LocalDate.now().toString();
        String raw = "{\"ok\":true,\"tool\":\"today_summary\",\"asOf\":\"" + date
                + "\",\"evidenceRefs\":[],\"data\":{\"date\":\"" + date
                + "\",\"planName\":null,\"plannedWorkouts\":[],"
                + "\"completedSession\":null,\"diet\":{\"recorded\":false},"
                + "\"latestWeightKg\":null,\"latestWeightDate\":null,\"session\":null}}";
        assertNotNull(grant().validateResult(AgentPolicy.TOOL_TODAY_SUMMARY, raw));
    }
}
