package intelligence.nutrition;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ALG-05 个人基线：中位数/分布/充分度、窗口裁剪、重建/删除/纠错/追加/移除。 */
class PersonalBaselineServiceTest {

    private static final LocalDate AS_OF = LocalDate.of(2026, 11, 30);
    private static final LocalDate FIRST_WEEK = LocalDate.of(2026, 10, 7);

    private final PersonalBaselineService service = new PersonalBaselineService();

    private List<PersonalBaselineSample> weeklySamples(double firstValue) {
        List<PersonalBaselineSample> samples = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            samples.add(new PersonalBaselineSample(FIRST_WEEK.plusWeeks(i), firstValue + i,
                    "test:" + i));
        }
        return samples;
    }

    @Test
    void rebuildComputesMedianAndInterquartileDistribution() {
        PersonalBaseline baseline = service.rebuild(PersonalBaselineService.METRIC_BODY_WEIGHT,
                weeklySamples(80.0), AS_OF);
        assertEquals(8, baseline.sampleCount());
        assertEquals(8, baseline.weeksCovered());
        assertEquals(83.5, baseline.median(), 1e-9);
        assertEquals(81.75, baseline.p25(), 1e-9);
        assertEquals(85.25, baseline.p75(), 1e-9);
        assertEquals("kg", baseline.unit());
        assertEquals(intelligence.DataCompleteness.FULL, baseline.metric().dataCompleteness());
        assertEquals(NutritionAlgorithmVersion.ALG_05, baseline.metric().algorithmVersion());
        assertTrue(baseline.method().contains("8W"));
        assertTrue(baseline.isSufficient());
        assertTrue(baseline.metric().window().contains(LocalDate.of(2026, 10, 7)));
        assertEquals(1, service.all().size());
        assertTrue(service.find(PersonalBaselineService.METRIC_BODY_WEIGHT).isPresent());
    }

    @Test
    void tooFewSamplesAreInsufficientAndMedianIsNull() {
        PersonalBaseline baseline = service.rebuild(PersonalBaselineService.METRIC_E1RM,
                weeklySamples(80.0).subList(0, 2), AS_OF);
        assertEquals(intelligence.DataCompleteness.INSUFFICIENT, baseline.metric().dataCompleteness());
        assertNull(baseline.median());
        assertNull(baseline.p25());
        assertFalse(baseline.isSufficient());
        assertTrue(baseline.metric().qualityFlags()
                .contains(NutritionFlags.BASELINE_INSUFFICIENT_SAMPLES));
    }

    @Test
    void fewSamplesInSingleWeekArePartialNotFull() {
        List<PersonalBaselineSample> samples = List.of(
                new PersonalBaselineSample(LocalDate.of(2026, 11, 16), 80.0, "a"),
                new PersonalBaselineSample(LocalDate.of(2026, 11, 17), 81.0, "b"),
                new PersonalBaselineSample(LocalDate.of(2026, 11, 18), 82.0, "c"),
                new PersonalBaselineSample(LocalDate.of(2026, 11, 19), 83.0, "d"),
                new PersonalBaselineSample(LocalDate.of(2026, 11, 20), 84.0, "e"));
        PersonalBaseline baseline = service.rebuild(PersonalBaselineService.METRIC_TRAINING_VOLUME,
                samples, AS_OF);
        assertEquals(intelligence.DataCompleteness.PARTIAL, baseline.metric().dataCompleteness());
        assertEquals(5, baseline.sampleCount());
        assertTrue(baseline.metric().qualityFlags()
                .contains(NutritionFlags.BASELINE_WEEKS_INSUFFICIENT));
        assertEquals(82.0, baseline.median(), 1e-9);
    }

    @Test
    void samplesOutsideWindowAreTrimmedAndFlagged() {
        PersonalBaselineService shortWindow = new PersonalBaselineService(new BaselinePolicy(4, 2, 4, 2));
        List<PersonalBaselineSample> samples = List.of(
                new PersonalBaselineSample(LocalDate.of(2026, 9, 1), 70.0, "old"),
                new PersonalBaselineSample(LocalDate.of(2026, 11, 4), 80.0, "a"),
                new PersonalBaselineSample(LocalDate.of(2026, 11, 11), 81.0, "b"),
                new PersonalBaselineSample(LocalDate.of(2026, 11, 18), 82.0, "c"),
                new PersonalBaselineSample(LocalDate.of(2026, 11, 25), 83.0, "d"));
        PersonalBaseline baseline = shortWindow.rebuild(PersonalBaselineService.METRIC_BODY_WEIGHT,
                samples, AS_OF);
        assertEquals(4, baseline.sampleCount());
        assertEquals(81.5, baseline.median(), 1e-9);
        assertTrue(baseline.metric().qualityFlags().contains(NutritionFlags.BASELINE_WINDOW_TRIMMED));
        assertEquals(PersonalBaselineService.METRIC_BODY_WEIGHT, baseline.metricId());
    }

    @Test
    void deleteRemovesMetricAndSamples() {
        service.rebuild(PersonalBaselineService.METRIC_BODY_WEIGHT, weeklySamples(80.0), AS_OF);
        assertTrue(service.delete(PersonalBaselineService.METRIC_BODY_WEIGHT));
        assertFalse(service.find(PersonalBaselineService.METRIC_BODY_WEIGHT).isPresent());
        assertTrue(service.all().isEmpty());
        assertFalse(service.delete(PersonalBaselineService.METRIC_BODY_WEIGHT));
    }

    @Test
    void correctReplacesSamplesAndRecomputes() {
        service.rebuild(PersonalBaselineService.METRIC_BODY_WEIGHT, weeklySamples(80.0), AS_OF);
        PersonalBaseline corrected = service.correct(PersonalBaselineService.METRIC_BODY_WEIGHT,
                weeklySamples(90.0), AS_OF);
        assertEquals(93.5, corrected.median(), 1e-9);
        assertEquals(8, corrected.sampleCount());
        assertTrue(corrected.sourceIds().contains("test:0"));
    }

    @Test
    void appendAndRemoveSampleRebuildBaseline() {
        service.rebuild(PersonalBaselineService.METRIC_BODY_WEIGHT, weeklySamples(80.0), AS_OF);
        PersonalBaseline appended = service.appendSample(PersonalBaselineService.METRIC_BODY_WEIGHT,
                new PersonalBaselineSample(LocalDate.of(2026, 11, 26), 100.0, "manual:100"), AS_OF);
        assertEquals(9, appended.sampleCount());
        assertEquals(84.0, appended.median(), 1e-9);
        assertTrue(appended.sourceIds().contains("manual:100"));
        PersonalBaseline removed = service.removeSample(PersonalBaselineService.METRIC_BODY_WEIGHT,
                "manual:100", AS_OF);
        assertEquals(8, removed.sampleCount());
        assertEquals(83.5, removed.median(), 1e-9);
    }

    @Test
    void clearAndDefaultUnits() {
        service.rebuild(PersonalBaselineService.METRIC_BODY_WEIGHT, weeklySamples(80.0), AS_OF);
        service.clear();
        assertTrue(service.all().isEmpty());
        assertEquals("kg", PersonalBaselineService.defaultUnitFor(PersonalBaselineService.METRIC_E1RM));
        assertEquals("sets", PersonalBaselineService.defaultUnitFor(PersonalBaselineService.METRIC_WORKING_SETS));
        assertEquals("ratio", PersonalBaselineService.defaultUnitFor(
                PersonalBaselineService.METRIC_DIET_COMPLETENESS));
        assertEquals("", PersonalBaselineService.defaultUnitFor("unknown.metric"));
    }
}
