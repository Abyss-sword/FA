package application.adaptive;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** RC2 结果评价边界：真实执行、目标达成与干预改善分离、混杂因素。 */
class OutcomeEvaluatorTest {

    private static OutcomePlan plan(double baseline, double target, double minChange,
                                    Double rangeLow, Double rangeHigh) {
        LocalDate today = LocalDate.now();
        return new OutcomePlan(1, target, rangeLow, rangeHigh, minChange, baseline, "dataset-v1",
                OutcomePlan.EXECUTION_NOT_EXECUTED, today.minusDays(7).toString(),
                today.minusDays(1).toString(), null, List.of("set:1"), "policy-v1", "卧推");
    }

    private static OutcomeEvaluator.Observation observation(double value, int samples) {
        return new OutcomeEvaluator.Observation(value, "kg", samples, "FULL", "dataset-v1",
                List.of("set:1"));
    }

    private static OutcomeEvaluator.Execution executed() {
        return new OutcomeEvaluator.Execution(OutcomePlan.EXECUTION_EXECUTED, true, 2,
                "实际训练 2 组", List.of("set:1", "set:2"));
    }

    @Test
    @DisplayName("目标已达不等于干预有效：基线=目标且观察值不变 → NOT_MET / ACHIEVED")
    void goalAchievementDoesNotImplyInterventionEffect() {
        OutcomeEvaluator.Result result = OutcomeEvaluator.evaluate(
                plan(100, 100, 1, null, null), "UP", observation(100, 2), executed(),
                List.of(), LocalDate.now());
        assertEquals(OutcomeEvaluation.NOT_MET, result.status());
        assertEquals(0.0, result.interventionDelta(), 1e-9);
        assertEquals(OutcomeEvaluator.GOAL_ACHIEVED, result.goalAchievement());
    }

    @Test
    @DisplayName("干预改善按基线变化：+5 达到最小有意义变化 → MET，同时目标仍为已达")
    void interventionDeltaUsesBaselineNotTarget() {
        OutcomeEvaluator.Result result = OutcomeEvaluator.evaluate(
                plan(100, 100, 3, null, null), "UP", observation(105, 2), executed(),
                List.of(), LocalDate.now());
        assertEquals(OutcomeEvaluation.MET, result.status());
        assertEquals(5.0, result.interventionDelta(), 1e-9);
        assertEquals(OutcomeEvaluator.GOAL_ACHIEVED, result.goalAchievement());
    }

    @Test
    @DisplayName("没有实际训练：即使有观测值也不得评价为 MET/未执行")
    void noActualTrainingIsNotExecuted() {
        OutcomeEvaluator.Execution plannedOnly = new OutcomeEvaluator.Execution(
                OutcomePlan.EXECUTION_PLANNED_ONLY, false, 0, "仅计划已改", List.of());
        OutcomeEvaluator.Result result = OutcomeEvaluator.evaluate(
                plan(100, 110, 2, null, null), "UP", observation(120, 4), plannedOnly,
                List.of(), LocalDate.now());
        assertEquals(OutcomeEvaluation.NOT_EXECUTED, result.status());
        assertNull(result.observedValue());
        assertTrue(result.limitations().contains("NO_ACTUAL_TRAINING"));
    }

    @Test
    @DisplayName("混杂因素优先于达成结论：CONFOUNDED，不归因")
    void confoundersBlockAttribution() {
        OutcomeEvaluator.Result result = OutcomeEvaluator.evaluate(
                plan(100, 110, 2, null, null), "UP", observation(120, 4), executed(),
                List.of("TRAVEL_WEEK"), LocalDate.now());
        assertEquals(OutcomeEvaluation.CONFOUNDED, result.status());
        assertTrue(result.limitations().contains("CONFOUNDERS_PRESENT"));
    }

    @Test
    @DisplayName("MAINTAIN 用维持带判定，不套 UP 目标")
    void maintainUsesBand() {
        OutcomeEvaluator.Result inside = OutcomeEvaluator.evaluate(
                plan(100, 100, 1, 95.0, 105.0), "MAINTAIN", observation(102, 3), executed(),
                List.of(), LocalDate.now());
        OutcomeEvaluator.Result outside = OutcomeEvaluator.evaluate(
                plan(100, 100, 1, 95.0, 105.0), "MAINTAIN", observation(110, 3), executed(),
                List.of(), LocalDate.now());
        assertEquals(OutcomeEvaluation.MET, inside.status());
        assertEquals(0.0, inside.interventionDelta(), 1e-9);
        assertEquals(OutcomeEvaluation.NOT_MET, outside.status());
        assertNotEquals(OutcomeEvaluation.MET, outside.status());
    }
}
