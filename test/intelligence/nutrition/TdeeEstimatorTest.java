package intelligence.nutrition;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** TDEE 候选估计：规范测试向量、门槛、异常与缺失边界。 */
class TdeeEstimatorTest {

    private final TdeeEstimator estimator = new TdeeEstimator(NutritionPolicy.defaults());

    @Test
    void specVectorMeanIntake2400AndSlope002Gives2246() {
        TdeeEstimate estimate = estimator.estimate(new TdeeEstimator.Input(
                NutritionTestFixtures.AS_OF, NutritionTestFixtures.tdeeWeights(),
                NutritionTestFixtures.tdeeIntakes()));

        assertTrue(estimate.isAvailable());
        assertEquals(2400.0, estimate.meanIntakeKcalPerDay(), 1e-9);
        assertEquals(0.02, estimate.slopeKgPerDay(), 1e-9);
        assertEquals(7700.0, estimate.kKcalPerKg(), 1e-9);
        assertEquals(2246.0, estimate.candidateKcalPerDay(), 1e-6);
        assertNotNull(estimate.uncertaintyLowKcalPerDay());
        assertNotNull(estimate.uncertaintyHighKcalPerDay());
        assertTrue(estimate.uncertaintyLowKcalPerDay() < 2246.0);
        assertTrue(estimate.uncertaintyHighKcalPerDay() > 2246.0);
        assertTrue(estimate.blockers().isEmpty());
        assertTrue(estimate.uncertaintyNote().contains("不是概率置信区间"));
        assertTrue(estimate.sourceIds().contains("tdee-window:" + estimate.windowStart()
                + ".." + estimate.windowEnd()));
    }

    @Test
    @DisplayName("同日多条记录按日合计，而不是只保留最后一条")
    void aggregatesSameDayRecordsInsteadOfLast() {
        List<DailyIntake> intakes = new ArrayList<>();
        LocalDate first = NutritionTestFixtures.TDEE_START;
        for (DailyIntake intake : NutritionTestFixtures.tdeeIntakes()) {
            if (!intake.date().equals(first)) {
                intakes.add(intake);
            }
        }
        intakes.add(DailyIntake.complete(first, 1200, 80, 30, 120));
        intakes.add(DailyIntake.complete(first, 1200, 80, 30, 120));
        TdeeEstimate estimate = estimator.estimate(new TdeeEstimator.Input(
                NutritionTestFixtures.AS_OF, NutritionTestFixtures.tdeeWeights(), intakes));
        assertEquals(2400.0, estimate.meanIntakeKcalPerDay(), 1e-9);
        assertEquals(23, estimate.completeDietDays());
    }

    @Test
    void completeDietDayBoundaryIs80Percent() {
        List<WeightSample> weights = NutritionTestFixtures.tdeeWeights();
        TdeeEstimate exactly80 = estimator.estimate(new TdeeEstimator.Input(
                NutritionTestFixtures.AS_OF, weights,
                NutritionTestFixtures.completeIntakes(NutritionTestFixtures.TDEE_START, 23, 2400.0)));
        assertTrue(exactly80.isAvailable());
        assertEquals(23, exactly80.completeDietDays());

        TdeeEstimate below80 = estimator.estimate(new TdeeEstimator.Input(
                NutritionTestFixtures.AS_OF, weights,
                NutritionTestFixtures.completeIntakes(NutritionTestFixtures.TDEE_START, 22, 2400.0)));
        assertFalse(below80.isAvailable());
        assertNull(below80.candidateKcalPerDay());
        assertTrue(below80.blockers().contains(NutritionFlags.TDEE_DIET_COMPLETENESS_BELOW_MIN));
        assertEquals(intelligence.DataCompleteness.INSUFFICIENT, below80.dataCompleteness());
    }

    @Test
    void partialAndEstimateDaysDoNotDiluteMeanIntakeWithZero() {
        List<DailyIntake> intakes = new ArrayList<>(NutritionTestFixtures.tdeeIntakes());
        intakes.add(DailyIntake.partial(NutritionTestFixtures.TDEE_START.plusDays(23), null));
        intakes.add(DailyIntake.estimate(NutritionTestFixtures.TDEE_START.plusDays(24), 500.0));
        TdeeEstimate estimate = estimator.estimate(new TdeeEstimator.Input(
                NutritionTestFixtures.AS_OF, NutritionTestFixtures.tdeeWeights(), intakes));
        assertTrue(estimate.isAvailable());
        assertEquals(2400.0, estimate.meanIntakeKcalPerDay(), 1e-9);
        assertEquals(2246.0, estimate.candidateKcalPerDay(), 1e-6);
    }

    @Test
    void weightGapOverSevenDaysBlocksUpdate() {
        List<WeightSample> weights = new ArrayList<>(NutritionTestFixtures.tdeeWeights());
        LocalDate gapStart = NutritionTestFixtures.TDEE_START.plusDays(5);
        LocalDate gapEnd = NutritionTestFixtures.TDEE_START.plusDays(14);
        weights.removeIf(sample -> !sample.date().isBefore(gapStart) && !sample.date().isAfter(gapEnd));
        TdeeEstimate estimate = estimator.estimate(new TdeeEstimator.Input(
                NutritionTestFixtures.AS_OF, weights, NutritionTestFixtures.tdeeIntakes()));
        assertFalse(estimate.isAvailable());
        assertTrue(estimate.blockers().contains(NutritionFlags.TDEE_WEIGHT_GAP_TOO_LONG));
    }

    @Test
    void rapidWaterFluctuationBlocksUpdate() {
        List<WeightSample> weights = new ArrayList<>(NutritionTestFixtures.tdeeWeights());
        LocalDate spikeDate = NutritionTestFixtures.TDEE_START.plusDays(10);
        for (int i = 0; i < weights.size(); i++) {
            WeightSample sample = weights.get(i);
            if (sample.date().equals(spikeDate)) {
                weights.set(i, new WeightSample(spikeDate, sample.weightKg() + 2.5));
            }
        }
        TdeeEstimate estimate = estimator.estimate(new TdeeEstimator.Input(
                NutritionTestFixtures.AS_OF, weights, NutritionTestFixtures.tdeeIntakes()));
        assertFalse(estimate.isAvailable());
        assertTrue(estimate.blockers().contains(NutritionFlags.TDEE_RAPID_WEIGHT_FLUCTUATION));
        assertFalse(estimate.anomalies().isEmpty());
    }

    @Test
    void tooFewWeighInsBlocksUpdate() {
        List<WeightSample> weights = new ArrayList<>();
        for (int i = 0; i < 28; i += 4) {
            weights.add(new WeightSample(NutritionTestFixtures.TDEE_START.plusDays(i), 80 + i * 0.01));
        }
        TdeeEstimate estimate = estimator.estimate(new TdeeEstimator.Input(
                NutritionTestFixtures.AS_OF, weights, NutritionTestFixtures.tdeeIntakes()));
        assertFalse(estimate.isAvailable());
        assertTrue(estimate.blockers().contains(NutritionFlags.TDEE_WEIGH_INS_BELOW_MIN));
        assertTrue(estimate.weighInsPerWeek() < 4.0);
    }

    @Test
    void shortSpanBlocksUpdate() {
        List<WeightSample> weights = NutritionTestFixtures.dailyWeights(
                NutritionTestFixtures.TDEE_START.plusDays(14), 14, 80.0, 0.02);
        TdeeEstimate estimate = estimator.estimate(new TdeeEstimator.Input(
                NutritionTestFixtures.AS_OF, weights, NutritionTestFixtures.tdeeIntakes()));
        assertFalse(estimate.isAvailable());
        assertTrue(estimate.blockers().contains(NutritionFlags.TDEE_SPAN_BELOW_MIN));
    }

    @Test
    void emptyDataIsExplicitlyInsufficientNotZero() {
        TdeeEstimate estimate = estimator.estimate(new TdeeEstimator.Input(
                NutritionTestFixtures.AS_OF, List.of(), List.of()));
        assertEquals(intelligence.DataCompleteness.INSUFFICIENT, estimate.dataCompleteness());
        assertNull(estimate.candidateKcalPerDay());
        assertNull(estimate.meanIntakeKcalPerDay());
        assertNull(estimate.slopeKgPerDay());
        assertTrue(estimate.blockers().contains(NutritionFlags.TDEE_NO_WEIGHT_SAMPLES));
        assertTrue(estimate.blockers().contains(NutritionFlags.TDEE_NO_COMPLETE_DIET_DAYS));
    }

    @Test
    void sameDayCompleteRecordsAreAggregatedNotSilentlyDiscarded() {
        List<DailyIntake> intakes = new ArrayList<>(NutritionTestFixtures.tdeeIntakes());
        intakes.add(DailyIntake.complete(NutritionTestFixtures.TDEE_START, 2400.0, 150, 80, 240));
        TdeeEstimate estimate = estimator.estimate(new TdeeEstimator.Input(
                NutritionTestFixtures.AS_OF, NutritionTestFixtures.tdeeWeights(), intakes));
        assertTrue(estimate.isAvailable());
        assertEquals(23, estimate.completeDietDays());
        assertEquals(2504.3478260869565, estimate.meanIntakeKcalPerDay(), 1e-6,
                "同日多条记录按日合计，而不是只保留最后一条");
    }

    @Test
    void twoWeightDaysCannotEstimateRobustSlope() {
        List<WeightSample> weights = List.of(
                new WeightSample(NutritionTestFixtures.TDEE_START, 80.0),
                new WeightSample(NutritionTestFixtures.AS_OF, 80.4));
        TdeeEstimate estimate = estimator.estimate(new TdeeEstimator.Input(
                NutritionTestFixtures.AS_OF, weights, NutritionTestFixtures.tdeeIntakes()));
        assertFalse(estimate.isAvailable());
        assertNull(estimate.slopeKgPerDay());
        assertTrue(estimate.blockers().contains(NutritionFlags.TDEE_SLOPE_UNAVAILABLE));
    }

    @Test
    void dietCompletenessUsesFullWindowAsDenominator() {
        TdeeEstimate estimate = estimator.estimate(new TdeeEstimator.Input(
                NutritionTestFixtures.AS_OF, NutritionTestFixtures.tdeeWeights(),
                NutritionTestFixtures.tdeeIntakes()));
        assertEquals(28, estimate.windowDays());
        assertEquals(23.0 / 28.0, estimate.completeDietRatio(), 1e-9);
        assertEquals(21, estimate.spanDays());
    }
}
