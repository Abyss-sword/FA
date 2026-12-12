package intelligence;

import org.junit.jupiter.api.Test;
import util.SimpleJson;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProgressionEngineTest {

    private final ProgressionEngine engine = new ProgressionEngine();

    private static final LocalDate DAY_1 = LocalDate.of(2026, 11, 1);
    private static final LocalDate DAY_2 = LocalDate.of(2026, 11, 8);

    private static PrescriptionInput doubleProgression(Double load, Double targetRir, boolean requireRir) {
        return new PrescriptionInput(3, 8, 12, load, targetRir, 2.5,
                ProgressionRule.DOUBLE_PROGRESSION, requireRir, 2.5);
    }

    private static List<ComparableSession> oneSessionOf(SetOutcome... sets) {
        return List.of(TestFixtures.comparable(DAY_1, "深蹲", "杠铃", "session:one", sets));
    }

    @Test
    void proposesIncreaseAtRepMaxWithTargetRir() {
        List<ComparableSession> history = oneSessionOf(
                TestFixtures.work(60, 12, 2.0), TestFixtures.work(60, 12, 2.0), TestFixtures.work(60, 12, 2.0));
        ProgressionDecision decision = engine.decide(doubleProgression(60.0, 2.0, true), history);
        assertEquals(ProgressionDecision.Decision.PROPOSE_INCREASE, decision.decision());
        assertEquals(62.5, decision.suggestedLoadKg(), 1e-9);
        assertTrue(decision.reasonCodes().contains(ReasonCodes.ALL_SETS_AT_REP_MAX));
        assertTrue(decision.reasonCodes().contains(ReasonCodes.EFFORT_GATE_PASSED));
        assertEquals(AlgorithmVersion.ALG_02, decision.algorithmVersion());
        assertEquals(List.of("session:one"), decision.evidenceRefs());
    }

    @Test
    void holdsWhenOneSetBelowRepMax() {
        List<ComparableSession> history = oneSessionOf(
                TestFixtures.work(60, 12, 2.0), TestFixtures.work(60, 12, 2.0), TestFixtures.work(60, 11, 2.0));
        ProgressionDecision decision = engine.decide(doubleProgression(60.0, 2.0, true), history);
        assertEquals(ProgressionDecision.Decision.HOLD_AND_PROGRESS_REPS, decision.decision());
        assertEquals(60.0, decision.suggestedLoadKg(), 1e-9);
        assertTrue(decision.reasonCodes().contains(ReasonCodes.NOT_ALL_SETS_AT_REP_MAX));
    }

    @Test
    void missingRirWhenRequiredDoesNotIncrease() {
        List<ComparableSession> history = oneSessionOf(
                TestFixtures.work(60, 12, null), TestFixtures.work(60, 12, null), TestFixtures.work(60, 12, null));
        ProgressionDecision decision = engine.decide(doubleProgression(60.0, 2.0, true), history);
        assertEquals(ProgressionDecision.Decision.HOLD_AND_PROGRESS_REPS, decision.decision());
        assertEquals(60.0, decision.suggestedLoadKg(), 1e-9);
        assertTrue(decision.reasonCodes().contains(ReasonCodes.RIR_REQUIRED_MISSING));
        assertEquals(ConfidenceClass.LOW, decision.confidenceClass());
    }

    @Test
    void missingRirWithRepsOnlyModeCanIncreaseButFlagsLowConfidence() {
        List<ComparableSession> history = oneSessionOf(
                TestFixtures.work(60, 12, null), TestFixtures.work(60, 12, null), TestFixtures.work(60, 12, null));
        ProgressionDecision decision = engine.decide(doubleProgression(60.0, 2.0, false), history);
        assertEquals(ProgressionDecision.Decision.PROPOSE_INCREASE, decision.decision());
        assertEquals(ConfidenceClass.LOW, decision.confidenceClass());
        assertTrue(decision.reasonCodes().contains(ReasonCodes.REPS_ONLY_MODE));
    }

    @Test
    void incompleteSetsDoNotTriggerIncrease() {
        List<ComparableSession> history = oneSessionOf(
                TestFixtures.work(60, 12, 2.0), TestFixtures.work(60, 12, 2.0),
                SetOutcome.incomplete(60, 12));
        ProgressionDecision decision = engine.decide(doubleProgression(60.0, 2.0, true), history);
        assertEquals(ProgressionDecision.Decision.HOLD_AND_PROGRESS_REPS, decision.decision());
        assertTrue(decision.reasonCodes().contains(ReasonCodes.INCOMPLETE_SETS));
    }

    @Test
    void warmupSetsDoNotTriggerIncrease() {
        List<ComparableSession> onlyWarmup = List.of(TestFixtures.comparable(DAY_1, "深蹲", "杠铃",
                "session:warmup", SetOutcome.warmup(60, 12), SetOutcome.warmup(60, 12)));
        ProgressionDecision decision = engine.decide(doubleProgression(60.0, 2.0, true), onlyWarmup);
        assertEquals(ProgressionDecision.Decision.INSUFFICIENT, decision.decision());
        assertNull(decision.suggestedLoadKg());
        List<ComparableSession> mixed = oneSessionOf(
                TestFixtures.work(60, 12, 2.0), TestFixtures.work(60, 12, 2.0), SetOutcome.warmup(60, 12));
        ProgressionDecision mixedDecision = engine.decide(doubleProgression(60.0, 2.0, true), mixed);
        assertEquals(ProgressionDecision.Decision.HOLD_AND_PROGRESS_REPS, mixedDecision.decision());
    }

    @Test
    void noHistoryReturnsInsufficient() {
        ProgressionDecision decision = engine.decide(doubleProgression(60.0, 2.0, true), List.of());
        assertEquals(ProgressionDecision.Decision.INSUFFICIENT, decision.decision());
        assertEquals(ConfidenceClass.INSUFFICIENT, decision.confidenceClass());
        assertNull(decision.suggestedLoadKg());
        assertTrue(decision.reasonCodes().contains(ReasonCodes.MISSING_HISTORY));
    }

    @Test
    void painReturnsReviewRequired() {
        List<ComparableSession> history = oneSessionOf(
                TestFixtures.work(60, 12, 2.0).withPain(true), TestFixtures.work(60, 12, 2.0),
                TestFixtures.work(60, 12, 2.0));
        ProgressionDecision decision = engine.decide(doubleProgression(60.0, 2.0, true), history);
        assertEquals(ProgressionDecision.Decision.REVIEW_REQUIRED, decision.decision());
        assertTrue(decision.reasonCodes().contains(ReasonCodes.PAIN_REPORTED));
        assertNull(decision.suggestedLoadKg());
    }

    @Test
    void failedSetReturnsReviewRequired() {
        List<ComparableSession> history = oneSessionOf(
                TestFixtures.work(60, 12, 2.0).withFailed(true), TestFixtures.work(60, 12, 2.0),
                TestFixtures.work(60, 12, 2.0));
        ProgressionDecision decision = engine.decide(doubleProgression(60.0, 2.0, true), history);
        assertEquals(ProgressionDecision.Decision.REVIEW_REQUIRED, decision.decision());
        assertTrue(decision.reasonCodes().contains(ReasonCodes.FAILED_SET));
    }

    @Test
    void differentEquipmentHistoryIsNotMixed() {
        List<ComparableSession> history = List.of(
                TestFixtures.comparable(DAY_1, "深蹲", "哑铃", "session:dumbbell",
                        TestFixtures.work(20, 12, 2.0), TestFixtures.work(20, 12, 2.0),
                        TestFixtures.work(20, 12, 2.0)),
                TestFixtures.comparable(DAY_2, "深蹲", "杠铃", "session:barbell",
                        TestFixtures.work(60, 8, 2.0), TestFixtures.work(60, 8, 2.0),
                        TestFixtures.work(60, 8, 2.0)));
        PrescriptionInput prescription = new PrescriptionInput(3, 8, 12, 60.0, 2.0, 2.5,
                ProgressionRule.DOUBLE_PROGRESSION, true, 2.5, null, "杠铃");
        ProgressionDecision decision = engine.decide(prescription, history);
        assertEquals(ProgressionDecision.Decision.HOLD_AND_PROGRESS_REPS, decision.decision());
        assertEquals(60.0, decision.suggestedLoadKg(), 1e-9);
        assertTrue(decision.evidenceRefs().contains("session:barbell"));
        assertFalse(decision.evidenceRefs().contains("session:dumbbell"));
    }

    @Test
    void incompatibleEquipmentOnlyReturnsInsufficient() {
        List<ComparableSession> history = List.of(TestFixtures.comparable(DAY_1, "深蹲", "哑铃",
                "session:dumbbell", TestFixtures.work(20, 12, 2.0), TestFixtures.work(20, 12, 2.0),
                TestFixtures.work(20, 12, 2.0)));
        PrescriptionInput prescription = new PrescriptionInput(3, 8, 12, 60.0, 2.0, 2.5,
                ProgressionRule.DOUBLE_PROGRESSION, true, 2.5, null, "杠铃");
        ProgressionDecision decision = engine.decide(prescription, history);
        assertEquals(ProgressionDecision.Decision.INSUFFICIENT, decision.decision());
        assertTrue(decision.reasonCodes().contains(ReasonCodes.INCOMPATIBLE_HISTORY));
    }

    @Test
    void differentTrackingTypeIsNotMixed() {
        List<ComparableSession> history = List.of(ComparableSession.of(DAY_1, "深蹲",
                TrackingType.BODYWEIGHT_REPS, "", "session:bodyweight",
                TestFixtures.work(0, 12, 2.0), TestFixtures.work(0, 12, 2.0),
                TestFixtures.work(0, 12, 2.0)));
        PrescriptionInput prescription = new PrescriptionInput(3, 8, 12, 60.0, 2.0, 2.5,
                ProgressionRule.DOUBLE_PROGRESSION, true, 2.5, "WEIGHT_REPS", null);
        ProgressionDecision decision = engine.decide(prescription, history);
        assertEquals(ProgressionDecision.Decision.INSUFFICIENT, decision.decision());
        assertTrue(decision.reasonCodes().contains(ReasonCodes.INCOMPATIBLE_HISTORY));
    }

    @Test
    void targetLoadIsDerivedFromHistoryWhenOmitted() {
        List<ComparableSession> history = oneSessionOf(
                TestFixtures.work(60, 12, 2.0), TestFixtures.work(60, 12, 2.0), TestFixtures.work(60, 12, 2.0));
        ProgressionDecision decision = engine.decide(doubleProgression(null, 2.0, true), history);
        assertEquals(ProgressionDecision.Decision.PROPOSE_INCREASE, decision.decision());
        assertEquals(62.5, decision.suggestedLoadKg(), 1e-9);
        assertTrue(decision.reasonCodes().contains(ReasonCodes.LOAD_DERIVED_FROM_HISTORY));
    }

    @Test
    void zeroStepCannotProposeIncrease() {
        List<ComparableSession> history = oneSessionOf(
                TestFixtures.work(60, 12, 2.0), TestFixtures.work(60, 12, 2.0), TestFixtures.work(60, 12, 2.0));
        PrescriptionInput prescription = new PrescriptionInput(3, 8, 12, 60.0, 2.0, 0.0,
                ProgressionRule.DOUBLE_PROGRESSION, true, 0.0);
        ProgressionDecision decision = engine.decide(prescription, history);
        assertEquals(ProgressionDecision.Decision.INSUFFICIENT, decision.decision());
        assertTrue(decision.reasonCodes().contains(ReasonCodes.LOAD_STEP_MISSING));
    }

    @Test
    void linearRuleProposesIncreaseWithLinearBranchReason() {
        List<ComparableSession> history = oneSessionOf(
                TestFixtures.work(60, 12, 2.0), TestFixtures.work(60, 12, 2.0), TestFixtures.work(60, 12, 2.0));
        PrescriptionInput prescription = new PrescriptionInput(3, 8, 12, 60.0, 2.0, 2.5,
                ProgressionRule.LINEAR, true, 2.5);
        ProgressionDecision decision = engine.decide(prescription, history);
        assertEquals(ProgressionDecision.Decision.PROPOSE_INCREASE, decision.decision());
        assertTrue(decision.reasonCodes().contains(ReasonCodes.RULE_LINEAR));
    }

    @Test
    void manualRuleNeverProposesIncrease() {
        List<ComparableSession> history = oneSessionOf(
                TestFixtures.work(60, 12, 2.0), TestFixtures.work(60, 12, 2.0), TestFixtures.work(60, 12, 2.0));
        PrescriptionInput prescription = new PrescriptionInput(3, 8, 12, 60.0, 2.0, 2.5,
                ProgressionRule.MANUAL, true, 2.5);
        ProgressionDecision decision = engine.decide(prescription, history);
        assertEquals(ProgressionDecision.Decision.HOLD_AND_PROGRESS_REPS, decision.decision());
        assertEquals(60.0, decision.suggestedLoadKg(), 1e-9);
        assertTrue(decision.reasonCodes().contains(ReasonCodes.MANUAL_RULE));
    }

    @Test
    void repeatedBelowMinWithHighEffortSuggestsReviewInsteadOfAutoDecrease() {
        List<ComparableSession> history = List.of(
                TestFixtures.comparable(DAY_1, "深蹲", "杠铃", "session:one",
                        TestFixtures.work(60, 6, 1.0), TestFixtures.work(60, 6, 1.0),
                        TestFixtures.work(60, 6, 1.0)),
                TestFixtures.comparable(DAY_2, "深蹲", "杠铃", "session:two",
                        TestFixtures.work(60, 6, 1.0), TestFixtures.work(60, 6, 1.0),
                        TestFixtures.work(60, 5, 1.0)));
        ProgressionDecision decision = engine.decide(doubleProgression(60.0, 2.0, true), history);
        assertEquals(ProgressionDecision.Decision.PROPOSE_REVIEW_OR_DECREASE, decision.decision());
        assertNull(decision.suggestedLoadKg());
        assertTrue(decision.reasonCodes().contains(ReasonCodes.REPEATED_BELOW_MIN));
    }

    @Test
    void rirGuidedProposesIncreaseWhenActualRirAboveTarget() {
        List<ComparableSession> history = oneSessionOf(
                TestFixtures.work(60, 12, 3.0), TestFixtures.work(60, 12, 3.0), TestFixtures.work(60, 12, 3.0));
        PrescriptionInput prescription = new PrescriptionInput(3, 8, 12, 60.0, 2.0, 2.5,
                ProgressionRule.RIR_GUIDED, true, 2.5);
        ProgressionDecision decision = engine.decide(prescription, history);
        assertEquals(ProgressionDecision.Decision.PROPOSE_INCREASE, decision.decision());
        assertEquals(62.5, decision.suggestedLoadKg(), 1e-9);
        assertTrue(decision.reasonCodes().contains(ReasonCodes.ABOVE_TARGET_RIR));
    }

    @Test
    void rirGuidedSuggestsReviewWhenMuchHarderThanTarget() {
        List<ComparableSession> history = oneSessionOf(
                TestFixtures.work(60, 12, 0.5), TestFixtures.work(60, 12, 0.5),
                TestFixtures.work(60, 12, 0.5));
        PrescriptionInput prescription = new PrescriptionInput(3, 8, 12, 60.0, 2.0, 2.5,
                ProgressionRule.RIR_GUIDED, true, 2.5);
        ProgressionDecision decision = engine.decide(prescription, history);
        assertEquals(ProgressionDecision.Decision.PROPOSE_REVIEW_OR_DECREASE, decision.decision());
        assertTrue(decision.reasonCodes().contains(ReasonCodes.BELOW_TARGET_RIR));
    }

    @Test
    void rirGuidedWithoutTargetRirIsInsufficient() {
        List<ComparableSession> history = oneSessionOf(
                TestFixtures.work(60, 12, 3.0), TestFixtures.work(60, 12, 3.0), TestFixtures.work(60, 12, 3.0));
        PrescriptionInput prescription = new PrescriptionInput(3, 8, 12, 60.0, null, 2.5,
                ProgressionRule.RIR_GUIDED, false, 2.5);
        ProgressionDecision decision = engine.decide(prescription, history);
        assertEquals(ProgressionDecision.Decision.INSUFFICIENT, decision.decision());
        assertTrue(decision.reasonCodes().contains(ReasonCodes.MISSING_TARGET_RIR));
    }

    @Test
    void displayUnitDoesNotAffectKgDecision() {
        List<ComparableSession> history = oneSessionOf(
                TestFixtures.work(60, 12, 2.0), TestFixtures.work(60, 12, 2.0), TestFixtures.work(60, 12, 2.0));
        ProgressionDecision decision = engine.decide(doubleProgression(60.0, 2.0, true), history);
        Map<String, Object> json = SimpleJson.asObject(SimpleJson.parse(decision.toJson()));
        assertEquals(62.5, SimpleJson.number(json, "suggestedLoadKg", 0), 1e-9);
        assertFalse(decision.toJson().contains("lb"));
    }

    @Test
    void equipmentStepRoundingIsDeterministic() {
        assertEquals(62.5, ProgressionEngine.roundToStep(63.5, 2.5), 1e-9);
        assertEquals(65.0, ProgressionEngine.roundToStep(63.8, 2.5), 1e-9);
        assertEquals(60.0, ProgressionEngine.roundToStep(60.0, 2.5), 1e-9);
    }
}
