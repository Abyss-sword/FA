package agent;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pi 传来的小数 windowDays 与 planName 不应被 Java 侧拒绝。 */
class AnalysisQueryPiArgsTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        AgentTestSupport.prepare(tempDir.resolve("data"));
        model.TrainingPlan plan = AgentTestSupport.createPlan("Pi Plan", "Bench Press");
        AgentTestSupport.saveSession(plan, LocalDate.now().minusDays(1), "Bench Press", 60, 8, 3);
    }

    @AfterEach
    void tearDown() {
        AgentTestSupport.cleanup();
    }

    @Test
    @DisplayName("windowDays 以字符串 28.0 传入也可执行")
    void acceptsDecimalStringWindowDays() {
        ToolResult result = new ToolRegistry().invoke("s-pi2", new AgentToolContext(null, "Pi Plan"),
                AgentPolicy.TOOL_ANALYSIS_QUERY,
                "{\"exerciseName\":\"Bench Press\",\"windowDays\":\"28.0\",\"planName\":\"Pi Plan\"}");
        assertTrue(result.ok(), result.payloadJson());
    }

    @Test
    @DisplayName("Bench Press + windowDays 28.0 + planName 可执行")
    void acceptsPiStyleArgs() {
        ToolResult result = new ToolRegistry().invoke("s-pi", new AgentToolContext(null, "Pi Plan"),
                AgentPolicy.TOOL_ANALYSIS_QUERY,
                "{\"exerciseName\":\"Bench Press\",\"windowDays\":28.0,\"planName\":\"Pi Plan\"}");
        assertTrue(result.ok(), result.payloadJson());
    }
}
