package intelligence;

import model.Exercise;
import model.MuscleGroup;
import model.TrainingPlan;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecommendationTest {

    private static final Instant NOW = Instant.parse("2026-11-01T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private final RecommendationService service = new RecommendationService(CLOCK);
    private final Exercise squat = TestFixtures.weighted("测试深蹲", MuscleGroup.LEGS);

    private ProgressionDecision increaseDecision() {
        return new ProgressionDecision(ProgressionDecision.Decision.PROPOSE_INCREASE, 62.5,
                List.of(ReasonCodes.ALL_SETS_AT_REP_MAX, ReasonCodes.EFFORT_GATE_PASSED),
                ConfidenceClass.MODERATE, List.of("session:one"), AlgorithmVersion.ALG_02);
    }

    @Test
    void progressionRecommendationCarriesDecisionEvidenceAndExpiry() {
        Recommendation recommendation = service.forProgression("测试深蹲", increaseDecision());
        assertEquals(RecommendationType.PROGRESSION, recommendation.type());
        assertEquals("PROPOSE_INCREASE", recommendation.decision());
        assertNull(recommendation.id());
        assertEquals(RecommendationStatus.ACTIVE, recommendation.status());
        assertEquals(NOW, recommendation.generatedAt());
        assertEquals(NOW.plus(7, ChronoUnit.DAYS), recommendation.expiresAt());
        assertEquals(ConfidenceClass.MODERATE, recommendation.confidenceClass());
        assertEquals(List.of("session:one"), recommendation.evidenceRefs());
        assertEquals("测试深蹲", recommendation.subjectId());
        assertTrue(recommendation.summary().contains("62.5"));
    }

    @Test
    void recommendationJsonRoundTripIsStable() {
        Recommendation recommendation = service.forProgression("测试深蹲", increaseDecision());
        String json = recommendation.toJson();
        Recommendation parsed = Recommendation.fromJson(json);
        assertEquals(json, parsed.toJson());
        assertEquals(recommendation.generatedAt(), parsed.generatedAt());
        assertEquals(recommendation.expiresAt(), parsed.expiresAt());
        assertNull(parsed.id());
        assertEquals(recommendation.reasonCodes(), parsed.reasonCodes());
    }

    @Test
    void recommendationExpiresAfterDefaultValidity() {
        Recommendation recommendation = service.forProgression("测试深蹲", increaseDecision());
        RecommendationService later = new RecommendationService(
                Clock.fixed(NOW.plus(8, ChronoUnit.DAYS), ZoneOffset.UTC));
        assertEquals(RecommendationStatus.EXPIRED, later.expireIfNeeded(recommendation).status());
        RecommendationService earlier = new RecommendationService(
                Clock.fixed(NOW.plus(6, ChronoUnit.DAYS), ZoneOffset.UTC));
        assertEquals(RecommendationStatus.ACTIVE, earlier.expireIfNeeded(recommendation).status());
    }

    @Test
    void loadRecoveryRecommendationIsDescriptiveOnly() {
        LoadRecoveryService loadService = new LoadRecoveryService();
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, LocalDate.of(2026, 11, 1),
                TestFixtures.record(squat, TestFixtures.set(100, 10)));
        TestFixtures.session(plan, LocalDate.of(2026, 11, 29),
                TestFixtures.record(squat, TestFixtures.set(200, 10)));
        LocalDate reference = LocalDate.of(2026, 11, 29);
        LoadRecoveryService.AcwrDescription acwr = loadService.acwr(plan, reference);
        LoadRecoveryService.RecoveryHints hints = loadService.recoveryHints(plan,
                LocalDateTime.of(2026, 11, 29, 20, 0), LoadRecoveryService.SubjectiveState.empty());
        Recommendation recommendation = service.forLoadRecovery("load", acwr, hints);
        assertEquals(RecommendationType.LOAD_RECOVERY, recommendation.type());
        assertEquals(RecommendationService.DECISION_DESCRIPTIVE_REVIEW, recommendation.decision());
        assertEquals(ConfidenceClass.LOW, recommendation.confidenceClass());
        assertTrue(recommendation.reasonCodes().contains(RecommendationService.REASON_ACWR_DESCRIPTIVE_ONLY));
        assertTrue(recommendation.reasonCodes().contains(RecommendationService.REASON_SUBJECTIVE_MISSING));
        assertTrue(recommendation.reasonCodes().contains(RecommendationService.REASON_TIME_UNKNOWN));
        assertEquals(AlgorithmVersion.ALG_03, recommendation.algorithmVersion());
        assertFalse(recommendation.summary().toLowerCase().contains("safe"));
    }

    @Test
    void loadRecoveryRecommendationIsInsufficientWithoutData() {
        LoadRecoveryService loadService = new LoadRecoveryService();
        TrainingPlan empty = new TrainingPlan("空计划");
        LoadRecoveryService.AcwrDescription acwr = loadService.acwr(empty, LocalDate.of(2026, 11, 29));
        LoadRecoveryService.RecoveryHints hints = loadService.recoveryHints(empty,
                LocalDateTime.of(2026, 11, 29, 20, 0), LoadRecoveryService.SubjectiveState.empty());
        Recommendation recommendation = service.forLoadRecovery("load", acwr, hints);
        assertEquals(RecommendationService.DECISION_INSUFFICIENT, recommendation.decision());
        assertEquals(ConfidenceClass.INSUFFICIENT, recommendation.confidenceClass());
        assertTrue(recommendation.reasonCodes().contains(RecommendationService.REASON_ACWR_UNAVAILABLE));
        assertTrue(recommendation.reasonCodes().contains(RecommendationService.REASON_NO_TRAINING_RECORD));
    }

    @Test
    void repositoryContractSupportsSaveQueryAndStatusUpdate() {
        MemoryRepository repository = new MemoryRepository();
        Recommendation active = service.forProgression("测试深蹲", increaseDecision());
        repository.save(active);
        assertEquals(1, repository.findByStatus(RecommendationStatus.ACTIVE).size());
        String id = repository.findByStatus(RecommendationStatus.ACTIVE).get(0).id();
        assertNotNull(id);
        repository.updateStatus(id, RecommendationStatus.ACCEPTED);
        assertTrue(repository.findByStatus(RecommendationStatus.ACTIVE).isEmpty());
        assertEquals(1, repository.findByStatus(RecommendationStatus.ACCEPTED).size());
    }

    @Test
    void idCanBeAssignedByPersistenceLayer() {
        Recommendation recommendation = service.forProgression("测试深蹲", increaseDecision());
        Recommendation saved = recommendation.withId("rec-1");
        assertEquals("rec-1", saved.id());
        assertNull(recommendation.id());
    }

    private static final class MemoryRepository implements RecommendationRepository {
        private final Map<String, Recommendation> byId = new LinkedHashMap<>();
        private int sequence = 0;

        @Override
        public void save(Recommendation recommendation) {
            String id = "rec-" + (++sequence);
            byId.put(id, recommendation.withId(id));
        }

        @Override
        public List<Recommendation> findByStatus(RecommendationStatus status) {
            return byId.values().stream().filter(rec -> rec.status() == status).toList();
        }

        @Override
        public void updateStatus(String id, RecommendationStatus status) {
            byId.computeIfPresent(id, (key, rec) -> rec.withStatus(status));
        }
    }
}
