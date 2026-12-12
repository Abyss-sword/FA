package intelligence.nutrition;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 体重平滑/趋势：7 日中位数/均值/EMA、缺失不插零、4 样本门槛。 */
class WeightSmootherTest {

    private static final LocalDate START = LocalDate.of(2026, 11, 10);

    @Test
    void sevenDayMedianIsRobustToSingleDayOutlier() {
        List<WeightSample> samples = List.of(
                new WeightSample(START, 80.0),
                new WeightSample(START.plusDays(1), 84.0),
                new WeightSample(START.plusDays(2), 82.0),
                new WeightSample(START.plusDays(3), 90.0),
                new WeightSample(START.plusDays(4), 78.0),
                new WeightSample(START.plusDays(5), 80.0),
                new WeightSample(START.plusDays(6), 84.0));
        WeightTrend median = WeightSmoother.analyze(samples, START.plusDays(6), WeightSmoothing.MEDIAN_7D);
        WeightTrend mean = WeightSmoother.analyze(samples, START.plusDays(6), WeightSmoothing.MEAN_7D);
        assertEquals(7, median.points().size());
        assertEquals(82.0, median.latestSmoothedKg(), 1e-9);
        assertEquals(578.0 / 7.0, mean.latestSmoothedKg(), 1e-9);
        assertTrue(mean.latestSmoothedKg() > median.latestSmoothedKg());
    }

    @Test
    void fewerThanFourSamplesHidesWeeklyTrend() {
        List<WeightSample> samples = List.of(
                new WeightSample(START, 80.0),
                new WeightSample(START.plusDays(2), 80.2),
                new WeightSample(START.plusDays(4), 80.4));
        WeightTrend trend = WeightSmoother.analyze(samples, START.plusDays(6), WeightSmoothing.MEDIAN_7D);
        assertNull(trend.weeklySlopeKgPerDay());
        assertFalse(trend.hasWeeklyTrend());
        assertTrue(trend.qualityFlags().contains(NutritionFlags.WEIGHT_TREND_INSUFFICIENT_SAMPLES));
        assertEquals(intelligence.DataCompleteness.PARTIAL, trend.dataCompleteness());
    }

    @Test
    void fourSamplesGiveWeeklySlope() {
        List<WeightSample> samples = List.of(
                new WeightSample(START, 80.0),
                new WeightSample(START.plusDays(2), 80.04),
                new WeightSample(START.plusDays(4), 80.08),
                new WeightSample(START.plusDays(6), 80.12));
        WeightTrend trend = WeightSmoother.analyze(samples, START.plusDays(6), WeightSmoothing.MEDIAN_7D);
        assertNotNull(trend.weeklySlopeKgPerDay());
        assertEquals(0.02, trend.weeklySlopeKgPerDay(), 1e-9);
        assertEquals(intelligence.DataCompleteness.FULL, trend.dataCompleteness());
    }

    @Test
    void missingDaysAreNotFilledWithZeroOrInventedPoints() {
        List<WeightSample> samples = List.of(
                new WeightSample(START, 80.0),
                new WeightSample(START.plusDays(3), 81.0),
                new WeightSample(START.plusDays(6), 82.0));
        WeightTrend trend = WeightSmoother.analyze(samples, START.plusDays(6), WeightSmoothing.MEDIAN_7D);
        assertEquals(3, trend.points().size());
        for (WeightTrend.Point point : trend.points()) {
            assertTrue(point.rawKg() > 0);
            assertNotNull(point.smoothedKg());
        }
        assertEquals(START.plusDays(6), trend.latestSampleDate());
    }

    @Test
    void emaIsGapAwareAndVersioned() {
        List<WeightSample> samples = List.of(
                new WeightSample(START, 80.0),
                new WeightSample(START.plusDays(2), 82.0));
        WeightTrend trend = WeightSmoother.analyze(samples, START.plusDays(2), WeightSmoothing.EMA_7D);
        double expected = (1.0 - Math.pow(1.0 - NutritionAlgorithmVersion.EMA_ALPHA, 2)) * 82.0
                + Math.pow(1.0 - NutritionAlgorithmVersion.EMA_ALPHA, 2) * 80.0;
        assertEquals(expected, trend.latestSmoothedKg(), 1e-9);
        assertEquals(WeightSmoother.METHOD_EMA, trend.method());
    }

    @Test
    void sameDayWeightsAreAggregatedByMedian() {
        List<WeightSample> samples = List.of(
                new WeightSample(START, 80.0),
                new WeightSample(START, 82.0));
        WeightTrend trend = WeightSmoother.analyze(samples, START, WeightSmoothing.MEDIAN_7D);
        assertEquals(1, trend.points().size());
        assertEquals(81.0, trend.points().get(0).rawKg(), 1e-9);
        assertTrue(trend.qualityFlags().contains(NutritionFlags.SAME_DAY_WEIGHTS_AGGREGATED));
    }

    @Test
    void noSamplesReturnsInsufficientWithoutZero() {
        WeightTrend trend = WeightSmoother.analyze(List.of(), START, WeightSmoothing.MEDIAN_7D);
        assertEquals(intelligence.DataCompleteness.INSUFFICIENT, trend.dataCompleteness());
        assertNull(trend.latestSmoothedKg());
        assertNull(trend.weeklySlopeKgPerDay());
        assertTrue(trend.points().isEmpty());
        assertTrue(trend.qualityFlags().contains(NutritionFlags.NO_WEIGHT_SAMPLES));
    }
}
