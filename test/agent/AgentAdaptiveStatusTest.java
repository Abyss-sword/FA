package agent;

import application.adaptive.GoalState;
import storage.AdaptiveDecisionStorage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;
import util.SimpleJson;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** P1-7：Agent 自适应查询工具只读返回目标/决策/结果与证据。 */
class AgentAdaptiveStatusTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        AgentTestSupport.prepare(tempDir.resolve("data"));
    }

    @AfterEach
    void tearDown() {
        AgentTestSupport.cleanup();
    }

    @Test
    @DisplayName("adaptive_status：只读查询目标/决策/结果，带证据与 readOnly 标记")
    void exposesAdaptiveStateReadOnly() {
        GoalState goal = new GoalState("goal-agent", Database.DEFAULT_PROFILE_ID, "STRENGTH",
                "strength_e1rm_kg", "UP", "卧推", 100.0, 8, "{}", 1, "HIGH", "ACTIVE",
                1, Instant.now().toString(), null, "kg", null, null, 1.0,
                GoalState.ACHIEVEMENT_IN_PROGRESS, null);
        new AdaptiveDecisionStorage().saveGoal(goal);

        ToolRegistry registry = new ToolRegistry();
        ToolResult result = registry.invoke("adaptive-session", AgentToolContext.defaults(),
                AgentPolicy.TOOL_ADAPTIVE_STATUS, "{}");

        assertTrue(result.ok(), result.payloadJson());
        Map<String, Object> payload = SimpleJson.asObject(SimpleJson.parse(result.payloadJson()));
        Map<String, Object> data = SimpleJson.asObject(payload.get("data"));
        assertTrue(SimpleJson.asArray(data.get("goals")).size() >= 1);
        assertEquals(Boolean.TRUE, data.get("readOnly"));
        assertFalse(SimpleJson.asArray(payload.get("evidenceRefs")).isEmpty());
        assertEquals(AgentPolicy.Decision.ALLOW,
                registry.authorize(AgentPolicy.TOOL_ADAPTIVE_STATUS, "{}").decision());
    }
}
