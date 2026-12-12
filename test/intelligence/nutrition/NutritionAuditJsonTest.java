package intelligence.nutrition;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 可追溯性：输出 JSON 带版本/来源/充分度，不可计算值必须为 null 而不是 0。 */
class NutritionAuditJsonTest {

    private final DynamicNutritionService nutrition = new DynamicNutritionService();

    @Test
    void insufficientAssessmentSerializesNullsNotZeroes() {
        NutritionAssessment assessment = nutrition.assess(NutritionRequest.of(NutritionProfile.empty(),
                List.of(), List.of(), LocalDate.of(2026, 11, 30)));
        String json = assessment.toJson();
        assertTrue(json.contains("\"decision\":\"INSUFFICIENT\""));
        assertTrue(json.contains("\"targets\":null"));
        assertTrue(json.contains("\"candidateKcalPerDay\":null"));
        assertTrue(json.contains("\"algorithmVersion\":\"M3-ALG-04 v1\""));
        assertTrue(json.contains("\"dataCompleteness\":\"INSUFFICIENT\""));
        assertFalse(json.contains("\"candidateKcalPerDay\":0"));
    }

    @Test
    void availableTargetsSerializeVersionUncertaintyAndMacroCheck() {
        NutritionRequest request = new NutritionRequest(NutritionTestFixtures.adultMale(),
                NutritionTestFixtures.tdeeWeights(), NutritionTestFixtures.tdeeIntakes(),
                NutritionTestFixtures.currentTargets(2200.0), Set.of(), null, MacroOverrides.empty(),
                NutritionTestFixtures.AS_OF, null);
        NutritionAssessment assessment = nutrition.assess(request);
        String targetsJson = assessment.targets().toJson();
        assertTrue(targetsJson.contains("\"macroEnergyCheck\":{"));
        assertTrue(targetsJson.contains("\"uncertaintyLowKcal\""));
        assertTrue(targetsJson.contains("\"basedOn\""));
        assertTrue(targetsJson.contains("\"algorithmVersion\":\"M3-ALG-04 v1\""));
        String assessmentJson = assessment.toJson();
        assertTrue(assessmentJson.contains("\"tdeeEstimate\":{"));
        assertTrue(assessmentJson.contains("\"weightTrend\":{"));
    }

    @Test
    void weeklyReviewSerializesWindowAndNonAttribution() {
        WeeklyReviewService service = new WeeklyReviewService();
        WeeklyReview review = service.review(new WeeklyReviewRequest(ReviewBasis.NATURAL_WEEK,
                LocalDate.of(2026, 11, 25), ZoneId.of("Asia/Shanghai"), List.of(), List.of(),
                List.of(), List.of(), List.of(), null));
        String json = review.toJson();
        assertTrue(json.contains("\"basis\":\"NATURAL_WEEK\""));
        assertTrue(json.contains("\"zoneId\":\"Asia/Shanghai\""));
        assertTrue(json.contains("\"nonAttributionNote\""));
        assertTrue(json.contains("\"window\":{"));
    }

    @Test
    void baselineAndCycleReviewSerializeIdentityAndVersions() {
        PersonalBaselineService baselines = new PersonalBaselineService();
        PersonalBaseline baseline = baselines.rebuild(PersonalBaselineService.METRIC_BODY_WEIGHT,
                List.of(new PersonalBaselineSample(LocalDate.of(2026, 11, 1), 80.0, "a"),
                        new PersonalBaselineSample(LocalDate.of(2026, 11, 8), 80.5, "b"),
                        new PersonalBaselineSample(LocalDate.of(2026, 11, 15), 81.0, "c"),
                        new PersonalBaselineSample(LocalDate.of(2026, 11, 22), 81.5, "d")),
                LocalDate.of(2026, 11, 30));
        String baselineJson = baseline.toJson();
        assertTrue(baselineJson.contains("\"metricId\":\"m3.baseline.body_weight_kg\""));
        assertTrue(baselineJson.contains("\"algorithmVersion\":\"M3-ALG-05 v1\""));

        CycleReviewService cycleService = new CycleReviewService();
        CycleReview review = cycleService.review(new CycleReviewRequest("周期",
                LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), List.of(), List.of(), List.of(), null));
        String cycleJson = review.toJson();
        assertTrue(cycleJson.contains("\"workouts\":["));
        assertTrue(cycleJson.contains("\"progressionEvents\":["));
        assertTrue(cycleJson.contains("\"nonAttributionNote\""));
    }
}
