package intelligence.nutrition;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ALG-04 动态营养：冷启动、TDEE 更新、调整上限、暂停/保持、安全闸门、手动覆盖、宏量一致性。 */
class DynamicNutritionServiceTest {

    private final DynamicNutritionService service = new DynamicNutritionService();

    private NutritionProfile profile(NutritionGoal goal, boolean pregnant, boolean medical,
                                     boolean eatingDisorder) {
        return new NutritionProfile(30, Sex.MALE, 180.0, goal, ActivityLevel.MODERATE,
                MacroPreference.BALANCED, pregnant, medical, eatingDisorder);
    }

    private NutritionRequest tdeeRequest(NutritionProfile profile, NutritionTargets current,
                                         Set<NutritionContextFlag> flags, NutritionPolicy policy) {
        return new NutritionRequest(profile, NutritionTestFixtures.tdeeWeights(),
                NutritionTestFixtures.tdeeIntakes(), current, flags, policy, MacroOverrides.empty(),
                NutritionTestFixtures.AS_OF, java.time.LocalDateTime.of(2026, 11, 30, 9, 0));
    }

    @Test
    void mifflinColdStartUsesExplicitFormulaAndActivityFactor() {
        NutritionAssessment assessment = service.initialEstimate(NutritionTestFixtures.adultMale(), 80.0);
        assertEquals(NutritionDecision.INITIAL_ESTIMATE, assessment.decision());
        assertNotNull(assessment.targets());
        assertTrue(assessment.targets().initialEstimate());
        assertEquals(2760.0, assessment.targets().caloriesKcal(), 1e-9);
        assertTrue(assessment.targets().basedOn().contains("MIFFLIN_ST_JEOR_1990"));
        assertTrue(assessment.targets().basedOn().contains("ACTIVITY_MODERATE"));
        assertTrue(assessment.warnings().contains(NutritionFlags.COLD_START_MAINTENANCE_ONLY));
        assertTrue(assessment.warnings().contains(NutritionFlags.INITIAL_ESTIMATE));
        assertTrue(assessment.targets().hasUncertainty());
    }

    @Test
    void missingAdultInformationFallsBackToWeightTimesThirty() {
        NutritionProfile profile = new NutritionProfile(30, Sex.MALE, null, NutritionGoal.MAINTENANCE,
                null, MacroPreference.BALANCED, false, false, false);
        NutritionAssessment assessment = service.initialEstimate(profile, 80.0);
        assertNotNull(assessment.targets());
        assertEquals(2400.0, assessment.targets().caloriesKcal(), 1e-9);
        assertTrue(assessment.targets().initialEstimate());
        assertTrue(assessment.targets().basedOn().contains("WEIGHT_X30"));
        assertTrue(assessment.warnings().contains(NutritionFlags.ROUGH_START_WEIGHT_X30));
        assertTrue(assessment.warnings().contains(NutritionFlags.ACTIVITY_UNSPECIFIED_FALLBACK));
    }

    @Test
    void noWeightMeansNoTargetAndNoDefaultSeventyKgAssumption() {
        NutritionAssessment assessment = service.initialEstimate(NutritionTestFixtures.adultMale(), null);
        assertEquals(NutritionDecision.INSUFFICIENT, assessment.decision());
        assertNull(assessment.targets());
        assertTrue(assessment.warnings().contains(NutritionFlags.NO_WEIGHT_NO_ASSUMPTION));
    }

    @Test
    void tdeeCandidateUpdatesTargetWithinWeeklyAdjustmentCap() {
        NutritionAssessment assessment = service.assess(tdeeRequest(NutritionTestFixtures.adultMale(),
                NutritionTestFixtures.currentTargets(2200.0), Set.of(), null));
        assertEquals(NutritionDecision.UPDATED, assessment.decision());
        assertNotNull(assessment.tdeeEstimate());
        assertEquals(2246.0, assessment.tdeeEstimate().candidateKcalPerDay(), 1e-6);
        assertNotNull(assessment.targets());
        assertEquals(2250.0, assessment.targets().caloriesKcal(), 1e-9);
        assertFalse(assessment.targets().initialEstimate());
        assertTrue(assessment.targets().macroEnergyCheck().consistent());
        assertTrue(assessment.targets().hasUncertainty());
    }

    @Test
    void fatLossAdjustmentIsCappedAt150KcalPerDayByDefault() {
        NutritionAssessment assessment = service.assess(tdeeRequest(
                profile(NutritionGoal.FAT_LOSS, false, false, false),
                NutritionTestFixtures.currentTargets(2200.0), Set.of(), null));
        assertEquals(NutritionDecision.UPDATED, assessment.decision());
        assertEquals(2050.0, assessment.targets().caloriesKcal(), 1e-9);
        assertTrue(assessment.warnings().contains(NutritionFlags.WEEKLY_ADJUSTMENT_CAPPED));
        assertTrue(assessment.targets().warnings().contains(NutritionFlags.WEEKLY_ADJUSTMENT_CAPPED));
    }

    @Test
    void weeklyAdjustmentCapIsConfigurable() {
        NutritionPolicy policy = NutritionPolicy.defaults().withWeeklyAdjustmentCapKcal(100);
        NutritionAssessment assessment = service.assess(tdeeRequest(
                profile(NutritionGoal.FAT_LOSS, false, false, false),
                NutritionTestFixtures.currentTargets(2200.0), Set.of(), policy));
        assertEquals(2100.0, assessment.targets().caloriesKcal(), 1e-9);
        assertEquals(policy, new DynamicNutritionService(policy).policy());
    }

    @Test
    void contextFlagPausesAndKeepsCurrentTarget() {
        NutritionTargets current = NutritionTestFixtures.currentTargets(2200.0);
        NutritionAssessment assessment = service.assess(tdeeRequest(NutritionTestFixtures.adultMale(),
                current, Set.of(NutritionContextFlag.ILLNESS), null));
        assertEquals(NutritionDecision.PAUSED, assessment.decision());
        assertNotNull(assessment.targets());
        assertEquals(2200.0, assessment.targets().caloriesKcal(), 1e-9);
        assertTrue(assessment.warnings().contains(NutritionFlags.PAUSED_BY_CONTEXT));
        assertTrue(assessment.warnings().contains("CONTEXT_PAUSED_ILLNESS"));
    }

    @Test
    void insufficientTdeeDataKeepsCurrentTargetInsteadOfForcingUpdate() {
        NutritionTargets current = NutritionTestFixtures.currentTargets(2200.0);
        NutritionRequest request = new NutritionRequest(NutritionTestFixtures.adultMale(),
                NutritionTestFixtures.tdeeWeights(), List.of(), current, Set.of(), null,
                MacroOverrides.empty(), NutritionTestFixtures.AS_OF, null);
        NutritionAssessment assessment = service.assess(request);
        assertEquals(NutritionDecision.KEPT_CURRENT, assessment.decision());
        assertNotNull(assessment.targets());
        assertEquals(2200.0, assessment.targets().caloriesKcal(), 1e-9);
        assertTrue(assessment.warnings().contains(NutritionFlags.KEPT_CURRENT_INSUFFICIENT_DATA));
    }

    @Test
    void minorFatLossIsBlockedAndOnlyMaintenanceEstimateIsGiven() {
        NutritionProfile minor = new NutritionProfile(16, Sex.MALE, 175.0, NutritionGoal.FAT_LOSS,
                ActivityLevel.LIGHT, MacroPreference.BALANCED, false, false, false);
        NutritionRequest request = new NutritionRequest(minor,
                List.of(new WeightSample(NutritionTestFixtures.AS_OF, 80.0)), List.of(), null, Set.of(),
                null, MacroOverrides.empty(), NutritionTestFixtures.AS_OF, null);
        NutritionAssessment assessment = service.assess(request);
        assertEquals(NutritionDecision.REFERRAL_RECOMMENDED, assessment.decision());
        assertNotNull(assessment.targets());
        assertEquals(2400.0, assessment.targets().caloriesKcal(), 1e-9);
        assertTrue(assessment.warnings().contains(NutritionFlags.MINOR_FAT_LOSS_BLOCKED));
        assertTrue(assessment.warnings().contains(NutritionFlags.SAFETY_MAINTENANCE_ONLY));
    }

    @Test
    void pregnancyGivesReferralAndNoNewTarget() {
        NutritionAssessment assessment = service.assess(tdeeRequest(
                profile(NutritionGoal.FAT_LOSS, true, false, false), null, Set.of(), null));
        assertEquals(NutritionDecision.REFERRAL_RECOMMENDED, assessment.decision());
        assertNull(assessment.targets());
        assertTrue(assessment.warnings().contains(NutritionFlags.PREGNANCY_REFERRAL));
    }

    @Test
    void eatingDisorderRiskNeverGetsAutomaticTargets() {
        NutritionAssessment assessment = service.assess(tdeeRequest(
                profile(NutritionGoal.MAINTENANCE, false, false, true), null, Set.of(), null));
        assertEquals(NutritionDecision.REFERRAL_RECOMMENDED, assessment.decision());
        assertNull(assessment.targets());
        assertTrue(assessment.warnings().contains(NutritionFlags.EATING_DISORDER_REFERRAL));
    }

    @Test
    void medicalFatLossBlocksDeficitButKeepsExistingTarget() {
        NutritionTargets current = NutritionTestFixtures.currentTargets(2200.0);
        NutritionAssessment assessment = service.assess(tdeeRequest(
                profile(NutritionGoal.FAT_LOSS, false, true, false), current, Set.of(), null));
        assertEquals(NutritionDecision.REFERRAL_RECOMMENDED, assessment.decision());
        assertNotNull(assessment.targets());
        assertEquals(2200.0, assessment.targets().caloriesKcal(), 1e-9);
        assertTrue(assessment.warnings().contains(NutritionFlags.MEDICAL_FAT_LOSS_BLOCKED));
        assertTrue(assessment.warnings().contains(NutritionFlags.MEDICAL_REFERRAL));
    }

    @Test
    void manualOverridesArePreservedAndMacroConsistencyIsChecked() {
        NutritionTargets base = NutritionTestFixtures.currentTargets(2000.0);
        NutritionTargets consistent = service.applyManualOverrides(base,
                NutritionTestFixtures.overrides(null, 150.0, 70.0, 180.0));
        assertEquals(2000.0, consistent.caloriesKcal(), 1e-9);
        assertEquals(150.0, consistent.proteinG(), 1e-9);
        assertTrue(consistent.macroEnergyCheck().consistent());
        assertTrue(consistent.warnings().contains(NutritionFlags.MANUAL_OVERRIDES_APPLIED));

        NutritionTargets mismatched = service.applyManualOverrides(base,
                NutritionTestFixtures.overrides(null, 200.0, 80.0, 250.0));
        assertEquals(2000.0, mismatched.caloriesKcal(), 1e-9);
        assertEquals(200.0, mismatched.proteinG(), 1e-9);
        assertFalse(mismatched.macroEnergyCheck().consistent());
        assertTrue(mismatched.warnings().contains(NutritionFlags.MACRO_CALORIE_MISMATCH_LABEL_TOLERANCE));
    }

    @Test
    void noDataAtAllReturnsInsufficientWithoutNumbers() {
        NutritionAssessment assessment = service.assess(NutritionRequest.of(NutritionProfile.empty(),
                List.of(), List.of(), NutritionTestFixtures.AS_OF));
        assertEquals(NutritionDecision.INSUFFICIENT, assessment.decision());
        assertNull(assessment.targets());
        assertEquals(intelligence.DataCompleteness.INSUFFICIENT, assessment.dataCompleteness());
        assertTrue(assessment.warnings().contains(NutritionFlags.NO_WEIGHT_NO_ASSUMPTION));
    }

    @Test
    void fatLossWithoutCurrentTargetAppliesGoalDeficitWithoutCapWarning() {
        NutritionAssessment assessment = service.assess(tdeeRequest(
                profile(NutritionGoal.FAT_LOSS, false, false, false), null, Set.of(), null));
        assertEquals(NutritionDecision.UPDATED, assessment.decision());
        assertEquals(1910.0, assessment.targets().caloriesKcal(), 1e-9);
        assertFalse(assessment.warnings().contains(NutritionFlags.WEEKLY_ADJUSTMENT_CAPPED));
    }

    @Test
    void policyAndBaselinePolicyRejectOutOfRangeConfiguration() {
        assertThrows(IllegalArgumentException.class,
                () -> new NutritionPolicy(20, 4, 0.8, 7, 1.5, 150, 150));
        assertThrows(IllegalArgumentException.class,
                () -> NutritionPolicy.defaults().withWeeklyAdjustmentCapKcal(400));
        assertThrows(IllegalArgumentException.class, () -> new BaselinePolicy(10, 4, 8, 4));
    }

    @Test
    void macrosDerivedFromGoalAndWeightAreEnergyConsistent() {
        NutritionAssessment assessment = service.assess(tdeeRequest(
                profile(NutritionGoal.MUSCLE_GAIN, false, false, false), null, Set.of(), null));
        assertEquals(NutritionDecision.UPDATED, assessment.decision());
        NutritionTargets targets = assessment.targets();
        assertTrue(targets.macroEnergyCheck().consistent(), targets.macroEnergyCheck().note());
        double macroCalories = targets.proteinG() * 4 + targets.fatG() * 9 + targets.carbsG() * 4;
        assertTrue(Math.abs(macroCalories - targets.caloriesKcal())
                <= targets.macroEnergyCheck().allowedDeltaKcal() + 1e-9);
    }
}
