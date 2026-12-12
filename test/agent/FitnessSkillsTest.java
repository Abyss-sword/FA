package agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import agent.skills.FitnessSkill;
import agent.skills.SkillContext;
import agent.skills.SkillRegistry;
import agent.skills.SkillResult;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Map;
import model.TrainingPlan;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** M4.5 第三批：版本化 Fitness Skills（规划/进阶/营养/周期复盘）确定性、只读、可审计。 */
class FitnessSkillsTest {

    @TempDir
    Path tempDir;

    private SkillRegistry registry;
    private SkillContext context;

    @BeforeEach
    void setUp() throws Exception {
        AgentTestSupport.prepare(tempDir.resolve("data"));
        TrainingPlan plan = AgentTestSupport.createPlan("技能计划", "卧推");
        LocalDate today = LocalDate.now();
        AgentTestSupport.saveSession(plan, today.minusDays(1), "卧推", 60, 8, 3);
        AgentTestSupport.saveSession(plan, today.minusDays(3), "卧推", 57.5, 8, 3);
        context = new SkillContext(null, plan.getName());
        registry = new SkillRegistry();
    }

    @AfterEach
    void tearDown() {
        AgentTestSupport.cleanup();
    }

    @Test
    @DisplayName("注册表包含 4 个版本化 Skill，版本稳定可列出")
    void registryListsVersionedSkills() {
        assertEquals(4, registry.skills().size());
        for (FitnessSkill skill : registry.skills()) {
            assertTrue(skill.version().startsWith("FA-SKILL-"));
        }
        String listed = registry.describeJson();
        assertTrue(listed.contains("training_planning"));
        assertTrue(listed.contains("progressive_overload"));
        assertTrue(listed.contains("nutrition_analysis"));
        assertTrue(listed.contains("cycle_review"));
    }

    @Test
    @DisplayName("训练规划/渐进超负荷返回结构化结果与证据；未知 Skill 拒绝")
    void runsReadOnlySkills() {
        SkillResult planning = registry.run("training_planning", context,
                Map.of("daysPerWeek", 3));
        assertTrue(planning.dataJson().contains("suggestedDaysPerWeek"));
        assertTrue(planning.evidenceRefs().size() >= 1);

        SkillResult progression = registry.run("progressive_overload", context,
                Map.of("exerciseName", "卧推", "sets", 3, "repMin", 8, "repMax", 12));
        assertTrue(progression.dataJson().contains("decision"));
        assertTrue(progression.evidenceRefs().size() >= 1);

        assertThrows(IllegalArgumentException.class,
                () -> registry.run("shell", context, Map.of()));
    }

    @Test
    @DisplayName("营养分析与周期复盘在数据不足时明确标注")
    void nutritionAndCycleReviewHonest() {
        SkillResult nutrition = registry.run("nutrition_analysis", context, Map.of());
        assertNotNull(nutrition.algorithmVersion());
        assertTrue(nutrition.dataJson().contains("dataCompleteness"));
        SkillResult cycle = registry.run("cycle_review", context,
                Map.of("start", LocalDate.now().minusDays(27).toString(),
                        "end", LocalDate.now().toString()));
        assertTrue(cycle.dataJson().contains("plannedWorkoutCount"));
        assertTrue(cycle.dataJson().contains("nonAttributionNote"));
    }
}