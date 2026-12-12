package agent;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 中文动作说法（如“卧推”）在 analysis_query 中应解析到计划里的英文动作名。 */
class AnalysisQueryAliasTest {

    @TempDir
    Path tempDir;

    private AgentToolContext context;

    @BeforeEach
    void setUp() throws Exception {
        AgentTestSupport.prepare(tempDir.resolve("data"));
        model.TrainingPlan plan = AgentTestSupport.createPlan("Alias Plan", "Bench Press");
        AgentTestSupport.saveSession(plan, LocalDate.now().minusDays(1), "Bench Press", 60, 8, 3);
        context = new AgentToolContext(null, plan.getName());
    }

    @AfterEach
    void tearDown() {
        AgentTestSupport.cleanup();
    }

    @Test
    @DisplayName("卧推 → Bench Press，不再 INVALID_ARGUMENT")
    void resolvesChineseAlias() {
        ToolResult result = new ToolRegistry().invoke("s-alias", context,
                AgentPolicy.TOOL_ANALYSIS_QUERY,
                "{\"exerciseName\":\"卧推\",\"windowDays\":28}");
        assertTrue(result.ok(), result.payloadJson());
        assertEquals("Bench Press", AgentTestSupport.payloadData(result).get("exerciseName"));
    }
}
