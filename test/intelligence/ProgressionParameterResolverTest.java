package intelligence;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 个体化进阶参数：默认值兼容 ALG-02，档案存在时按经验/负荷调整。 */
class ProgressionParameterResolverTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 1);

    @Test
    @DisplayName("无档案时保持既有默认：2.5kg、双重渐进、RIR 门槛按调用方默认")
    void defaultsWithoutProfile() {
        ProgressionParameterResolver.Parameters params = ProgressionParameterResolver.resolve(
                null, null, 2.0, 60, 2.5, ProgressionRule.DOUBLE_PROGRESSION, true);
        assertEquals(2.5, params.loadStepKg(), 1e-9);
        assertEquals(ProgressionRule.DOUBLE_PROGRESSION, params.rule());
        assertTrue(params.requireRir());
        assertEquals("UNKNOWN", params.experienceBand());
        assertTrue(params.reasonCodes().contains("PROFILE_EXPERIENCE_UNKNOWN"));
    }

    @Test
    @DisplayName("初学者小负荷：步长降到 1kg，且不因缺 RIR 卡住加重")
    void beginnerUsesSmallStepAndRepsMode() {
        ProgressionParameterResolver.Parameters params = ProgressionParameterResolver.resolve(
                "beginner", null, 2.0, 30, 2.5, ProgressionRule.RIR_GUIDED, true);
        assertEquals(1.0, params.loadStepKg(), 1e-9);
        assertFalse(params.requireRir());
        assertEquals("BEGINNER", params.experienceBand());
        assertTrue(params.reasonCodes().contains("STEP_1KG_SMALL_LOAD"));
        assertEquals(ProgressionRule.DOUBLE_PROGRESSION, params.rule(),
                "初学者从 RIR 引导切到双重渐进，避免长期卡在维持");
    }

    @Test
    @DisplayName("初学者大负荷不减小步长")
    void beginnerHeavyLoadKeepsDefaultStep() {
        ProgressionParameterResolver.Parameters params = ProgressionParameterResolver.resolve(
                "BEGINNER", null, null, 80, 2.5, ProgressionRule.DOUBLE_PROGRESSION, false);
        assertEquals(2.5, params.loadStepKg(), 1e-9);
        assertFalse(params.requireRir(), "目标 RIR 为空时不得要求 RIR");
    }

    @Test
    @DisplayName("步长只来自显式最小增量：高级身份不放大步长；力量目标切线性")
    void advancedUsesExplicitIncrementNotExperience() {
        ProgressionParameterResolver.Parameters withIncrement = ProgressionParameterResolver.resolve(
                "ADVANCED", "STRENGTH", null, null, 5.0, 3.0, 100, 2.5,
                ProgressionRule.DOUBLE_PROGRESSION, false, true, 3);
        assertEquals(5.0, withIncrement.loadStepKg(), 1e-9);
        assertEquals(ProgressionRule.LINEAR, withIncrement.rule());
        assertTrue(withIncrement.reasonCodes().contains("RULE_LINEAR_STRENGTH"));
        assertTrue(withIncrement.reasonCodes().contains("MIN_INCREMENT_5"));

        ProgressionParameterResolver.Parameters withoutIncrement = ProgressionParameterResolver.resolve(
                "ADVANCED", null, null, null, null, 2.0, 100, 2.5,
                ProgressionRule.DOUBLE_PROGRESSION, false, true, 3);
        assertEquals(2.5, withoutIncrement.loadStepKg(), 1e-9,
                "高级身份不得直接推导更大步长");
        assertTrue(withoutIncrement.reasonCodes().contains("STEP_FROM_EQUIPMENT_ONLY"));
    }

    @Test
    @DisplayName("中间水平保持默认步长；无效步长回退 2.5")
    void intermediateAndInvalidFallback() {
        ProgressionParameterResolver.Parameters params = ProgressionParameterResolver.resolve(
                "intermediate", "MUSCLE_GAIN", 2.0, 60, 2.5,
                ProgressionRule.DOUBLE_PROGRESSION, false);
        assertEquals(2.5, params.loadStepKg(), 1e-9);

        ProgressionParameterResolver.Parameters fallback = ProgressionParameterResolver.resolve(
                "INTERMEDIATE", null, null, 60, 0, ProgressionRule.DOUBLE_PROGRESSION, false);
        assertEquals(2.5, fallback.loadStepKg(), 1e-9);
    }

    @Test
    @DisplayName("个体化参数直接改变引擎建议重量")
    void parametersDriveEngineDecision() {
        List<ComparableSession> history = List.of(TestFixtures.comparable(DAY, "卧推", "杠铃", "session:bench",
                TestFixtures.work(30, 12, 2.0), TestFixtures.work(30, 12, 2.0), TestFixtures.work(30, 12, 2.0)));
        ProgressionParameterResolver.Parameters beginner = ProgressionParameterResolver.resolve(
                "BEGINNER", null, 2.0, 30, 2.5, ProgressionRule.RIR_GUIDED, true);
        PrescriptionInput beginnerInput = new PrescriptionInput(3, 8, 12, 30.0, 2.0,
                beginner.loadStepKg(), beginner.rule(), beginner.requireRir(), beginner.loadStepKg());
        ProgressionDecision beginnerDecision = new ProgressionEngine().decide(beginnerInput, history);
        assertEquals(ProgressionDecision.Decision.PROPOSE_INCREASE, beginnerDecision.decision());
        assertEquals(31.0, beginnerDecision.suggestedLoadKg(), 1e-9);

        List<ComparableSession> heavy = List.of(TestFixtures.comparable(DAY, "卧推", "杠铃", "session:heavy",
                TestFixtures.work(100, 12, 2.0), TestFixtures.work(100, 12, 2.0), TestFixtures.work(100, 12, 2.0)));
        ProgressionParameterResolver.Parameters advanced = ProgressionParameterResolver.resolve(
                "ADVANCED", null, null, null, 5.0, 2.0, 100, 2.5,
                ProgressionRule.DOUBLE_PROGRESSION, true, true, 3);
        PrescriptionInput advancedInput = new PrescriptionInput(3, 8, 12, 100.0, 2.0,
                advanced.loadStepKg(), advanced.rule(), advanced.requireRir(), advanced.loadStepKg());
        ProgressionDecision advancedDecision = new ProgressionEngine().decide(advancedInput, heavy);
        assertEquals(105.0, advancedDecision.suggestedLoadKg(), 1e-9);
    }
}
