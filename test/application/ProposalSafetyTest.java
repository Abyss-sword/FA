package application;

import application.ProposalService.ApplyOutcome;
import application.ProposalService.ApplyStatus;
import application.ProposalService.ExerciseChoice;
import application.ProposalService.ProposalBasis;
import application.ProposalService.ProposalView;
import application.ProposalService.ScheduleAdjustment;
import intelligence.AlgorithmVersion;
import intelligence.ConfidenceClass;
import intelligence.Recommendation;
import intelligence.RecommendationStatus;
import intelligence.RecommendationType;
import application.ProposalService.WorkoutChoice;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;
import storage.ProposalStorage;
import util.SimpleJson;
import util.StoragePaths;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 3.3 硬化 D1-D5：提案安全校验、审计与结果一致、反向提案。
 *
 * <p>使用真实临时 SQLite（v15 迁移后）直接插入 adaptive_goal/adaptive_policy/
 * decision_event/planned_workout 行；不依赖 lead 的自适应服务实现。</p>
 */
class ProposalSafetyTest {

    @TempDir
    static Path tempDir;

    private static final String PROFILE_ID = Database.DEFAULT_PROFILE_ID;
    private static final int GOAL_VERSION = 2;

    @BeforeAll
    static void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
    }

    @AfterAll
    static void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    // ------------------------------------------------------------------
    // 测试数据
    // ------------------------------------------------------------------

    private record ExerciseSeed(String name, double weight, int sets, int reps) {
    }

    private record Fixture(String workoutUuid, String goalId, String policyId, String policyVersion,
                           String decisionId) {
    }

    private record ProposalRow(String state, String decisionId, String goalId, Integer goalRevision,
                               String evidenceJson, String policyVersion, String origin,
                               String parentProposalId, String payloadJson) {
    }

    /** 一个可直接创建合法提案的完整夹具：ACTIVE 目标 revision 2 + 允许提案策略 + UP/HIGH 决策。 */
    private static Fixture fixture(String suffix, double weight) {
        String goalId = "goal-" + suffix;
        String policyId = "policy-id-" + suffix;
        String policyVersion = "policy-version-" + suffix;
        String decisionId = "decision-" + suffix;
        String workoutUuid = seedWorkout("安全合同-" + suffix, LocalDate.now().plusDays(3),
                "推力日", List.of(new ExerciseSeed("卧推", weight, 3, 8)), "PLANNED");
        seedGoal(goalId, GOAL_VERSION, "ACTIVE");
        seedPolicy(policyId, policyVersion, 0.05, "[\"COLLECT_MORE_DATA\",\"PROPOSE_CHANGE\"]",
                "{}", "STEADY");
        seedDecision(decisionId, goalId, "PROPOSE_CHANGE", GOAL_VERSION, "UP", "HIGH",
                "[\"set:evidence-1\"]", policyVersion, Instant.now().toString(),
                suggestionJson(workoutUuid, "安全合同-" + suffix, weight));
        return new Fixture(workoutUuid, goalId, policyId, policyVersion, decisionId);
    }

    private static ProposalBasis basis(Fixture fixture) {
        return new ProposalBasis(fixture.decisionId(), fixture.goalId(), GOAL_VERSION,
                List.of("set:evidence-1"), fixture.policyVersion(), "卧推进步趋势", "ADAPTIVE_DECISION", null);
    }

    private static ScheduleAdjustment adjustment(Fixture fixture, double from, double to, long revision) {
        return new ScheduleAdjustment(fixture.workoutUuid(), "卧推", from, to, revision, null);
    }

    private static String suggestionJson(String workoutUuid, String planName, double fromWeight) {
        double target = Math.round((fromWeight + 2.5) * 100.0) / 100.0;
        String suggestion = "{\"status\":\"ACTIONABLE\",\"exerciseName\":\"卧推\","
                + "\"workoutUuid\":\"" + workoutUuid + "\",\"planName\":\"" + planName + "\","
                + "\"fromWeightKg\":" + fromWeight + ",\"suggestedToWeightKg\":" + target + ","
                + "\"allowedMinWeightKg\":" + target + ",\"allowedMaxWeightKg\":" + target + "}";
        return "{\"loadSuggestion\":" + suggestion + "}";
    }

    private static String seedRecommendation(String workoutUuid, String exerciseName,
                                             RecommendationStatus status, Instant expiresAt) {
        Recommendation recommendation = new Recommendation(UUID.randomUUID().toString(),
                RecommendationType.PROGRESSION, "PROPOSE_INCREASE", List.of("ALL_SETS_AT_REP_MAX"),
                List.of("session:test"), ConfidenceClass.MODERATE, AlgorithmVersion.CURRENT,
                Instant.now(), expiresAt, status, workoutUuid + "|" + exerciseName,
                "测试建议：同动作可比表现满足后小幅加重");
        Recommendation withParameter = recommendation.withParameter(
                intelligence.RecommendationParameter.forLoad(exerciseName, 60, 62.5, 2.5));
        new StoredRecommendationRepository().save(withParameter, null);
        return withParameter.id();
    }

    private static String recommendationIdOf(String evidenceJson) {
        for (Object item : SimpleJson.asArray(SimpleJson.parse(evidenceJson))) {
            String value = String.valueOf(item);
            if (value.startsWith("recommendation:")) {
                return value.substring("recommendation:".length());
            }
        }
        return null;
    }

    private static String seedWorkout(String planName, LocalDate date, String name,
                                      List<ExerciseSeed> exercises, String state) {
        String uuid = UUID.randomUUID().toString();
        Database.inTransaction(connection -> {
            long workoutId;
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO planned_workout(plan_name, workout_date, name, focus, uuid, profile_id,"
                            + " prescription_json, state, revision) VALUES (?,?,?,?,?,?,?,?,1)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, planName);
                ps.setDate(2, java.sql.Date.valueOf(date));
                ps.setString(3, name);
                ps.setString(4, "push");
                ps.setString(5, uuid);
                ps.setString(6, PROFILE_ID);
                ps.setString(7, prescription(exercises));
                ps.setString(8, state);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    if (!keys.next()) {
                        throw new SQLException("未获得日程 id");
                    }
                    workoutId = keys.getLong(1);
                }
            }
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO planned_workout_exercise(workout_id, sort_order, name, sets, reps,"
                            + " rpe, weight) VALUES (?,?,?,?,?,?,?)")) {
                int order = 1;
                for (ExerciseSeed exercise : exercises) {
                    ps.setLong(1, workoutId);
                    ps.setInt(2, order++);
                    ps.setString(3, exercise.name());
                    ps.setInt(4, exercise.sets());
                    ps.setInt(5, exercise.reps());
                    ps.setDouble(6, 8.0);
                    ps.setDouble(7, exercise.weight());
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            return null;
        }, "插入测试日程失败");
        return uuid;
    }

    private static String prescription(List<ExerciseSeed> exercises) {
        StringBuilder builder = new StringBuilder("{\"exercises\":[");
        for (int index = 0; index < exercises.size(); index++) {
            ExerciseSeed exercise = exercises.get(index);
            if (index > 0) {
                builder.append(',');
            }
            builder.append("{\"name\":\"").append(exercise.name()).append("\",\"plannedSets\":[");
            for (int set = 0; set < Math.max(1, exercise.sets()); set++) {
                if (set > 0) {
                    builder.append(',');
                }
                builder.append("{\"weight\":").append(exercise.weight())
                        .append(",\"reps\":").append(exercise.reps()).append('}');
            }
            builder.append("]}");
        }
        return builder.append("]}").toString();
    }

    private static void seedGoal(String goalId, int goalVersion, String state) {
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO adaptive_goal(id, profile_id, goal_type, target_metric_id,"
                            + " target_direction, target_scope, target_value, horizon_weeks,"
                            + " constraints_json, priority, confidence, state, revision, created_at,"
                            + " updated_at, goal_version) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                ps.setString(1, goalId);
                ps.setString(2, PROFILE_ID);
                ps.setString(3, "STRENGTH");
                ps.setString(4, "strength_top_weight_kg");
                ps.setString(5, "UP");
                ps.setString(6, "卧推");
                ps.setDouble(7, 70);
                ps.setInt(8, 8);
                ps.setString(9, "{}");
                ps.setInt(10, 1);
                ps.setString(11, "HIGH");
                ps.setString(12, state);
                ps.setInt(13, goalVersion);
                ps.setString(14, Instant.now().toString());
                ps.setString(15, Instant.now().toString());
                ps.setInt(16, goalVersion);
                ps.executeUpdate();
            }
            return null;
        }, "插入目标失败");
    }

    private static void seedPolicy(String policyId, String version, double maxChange,
                                   String allowedActionsJson, String guardrailsJson,
                                   String requiredConfidence) {
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO adaptive_policy(id, profile_id, version, goal_type,"
                            + " allowed_actions_json, guardrails_json, max_change_per_cycle,"
                            + " min_cooldown_days, required_confidence, enabled, created_at)"
                            + " VALUES (?,?,?,?,?,?,?,?,?,?,?)")) {
                ps.setString(1, policyId);
                ps.setString(2, PROFILE_ID);
                ps.setString(3, version);
                ps.setString(4, "STRENGTH");
                ps.setString(5, allowedActionsJson);
                ps.setString(6, guardrailsJson);
                ps.setDouble(7, maxChange);
                ps.setInt(8, 7);
                ps.setString(9, requiredConfidence);
                ps.setInt(10, 1);
                ps.setString(11, Instant.now().toString());
                ps.executeUpdate();
            }
            return null;
        }, "插入策略失败");
    }

    private static void seedDecision(String decisionId, String goalId, String action,
                                     Integer goalRevision, String direction, String confidence,
                                     String evidenceJson, String policyVersion, String createdAt,
                                     String proposedJson) {
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO decision_event(id, profile_id, goal_id, baseline_id,"
                            + " finding_ids_json, action, proposed_change_json, reason_codes_json,"
                            + " policy_version, algorithm_version, actor, before_revision,"
                            + " after_revision, created_at, confidence, evidence_json, goal_revision,"
                            + " suggested_direction) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                ps.setString(1, decisionId);
                ps.setString(2, PROFILE_ID);
                ps.setString(3, goalId);
                ps.setString(4, null);
                ps.setString(5, "[]");
                ps.setString(6, action);
                ps.setString(7, proposedJson == null ? "{}" : proposedJson);
                ps.setString(8, "[]");
                ps.setString(9, policyVersion);
                ps.setString(10, "TEST");
                ps.setString(11, "SYSTEM");
                ps.setNull(12, java.sql.Types.INTEGER);
                ps.setNull(13, java.sql.Types.INTEGER);
                ps.setString(14, createdAt);
                ps.setString(15, confidence);
                ps.setString(16, evidenceJson);
                if (goalRevision == null) {
                    ps.setNull(17, java.sql.Types.INTEGER);
                } else {
                    ps.setInt(17, goalRevision);
                }
                ps.setString(18, direction);
                ps.executeUpdate();
            }
            return null;
        }, "插入决策失败");
    }

    private static void execute(String sql, Object... parameters) {
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                for (int index = 0; index < parameters.length; index++) {
                    ps.setObject(index + 1, parameters[index]);
                }
                ps.executeUpdate();
            }
            return null;
        }, "执行测试 SQL 失败：" + sql);
    }

    private static ProposalRow proposalRow(String proposalId) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT state, decision_id, goal_id, goal_revision, evidence_json,"
                             + " policy_version, origin, parent_proposal_id, payload_json"
                             + " FROM action_proposal WHERE id = ?")) {
            ps.setString(1, proposalId);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "提案行应存在：" + proposalId);
                int goalRevision = rs.getInt("goal_revision");
                return new ProposalRow(rs.getString("state"), rs.getString("decision_id"),
                        rs.getString("goal_id"), rs.wasNull() ? null : goalRevision,
                        rs.getString("evidence_json"), rs.getString("policy_version"),
                        rs.getString("origin"), rs.getString("parent_proposal_id"),
                        rs.getString("payload_json"));
            }
        } catch (SQLException e) {
            throw new AssertionError(e);
        }
    }

    private static double exerciseWeight(String workoutUuid) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT e.weight FROM planned_workout_exercise e"
                             + " JOIN planned_workout w ON w.id = e.workout_id"
                             + " WHERE w.uuid = ? AND e.name = '卧推' ORDER BY e.id LIMIT 1")) {
            ps.setString(1, workoutUuid);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "日程应存在动作行");
                return rs.getDouble(1);
            }
        } catch (SQLException e) {
            throw new AssertionError(e);
        }
    }

    private static int workoutRevision(String workoutUuid) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT revision FROM planned_workout WHERE uuid = ?")) {
            ps.setString(1, workoutUuid);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "日程应存在：" + workoutUuid);
                return rs.getInt(1);
            }
        } catch (SQLException e) {
            throw new AssertionError(e);
        }
    }

    private static long auditCount(String proposalId, String action) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT COUNT(*) FROM audit_event WHERE proposal_id = ? AND action = ?")) {
            ps.setString(1, proposalId);
            ps.setString(2, action);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        } catch (SQLException e) {
            throw new AssertionError(e);
        }
    }

    private static String auditAfterJson(String proposalId, String action) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT after_json FROM audit_event WHERE proposal_id = ? AND action = ?"
                             + " ORDER BY at DESC LIMIT 1")) {
            ps.setString(1, proposalId);
            ps.setString(2, action);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (SQLException e) {
            throw new AssertionError(e);
        }
    }

    private static DomainError rejected(Fixture fixture, String expectedCode,
                                        ProposalService.ScheduleAdjustment adjustment,
                                        ProposalBasis basis) {
        ProposalService service = new ProposalService();
        int before = service.proposalsForDecision(fixture.decisionId()).size();
        DomainError error = assertThrows(DomainError.class,
                () -> service.createScheduleWeightAdjustment(adjustment, basis),
                "应拒绝创建提案（" + expectedCode + "）");
        assertTrue(error.getMessage().contains("[" + expectedCode + "]"),
                "应返回稳定 reasonCode " + expectedCode + "，实际：" + error.getMessage());
        assertEquals(before, service.proposalsForDecision(fixture.decisionId()).size(),
                "被拒绝时不得新增提案行");
        return error;
    }

    // ------------------------------------------------------------------
    // D1-D3：创建前安全校验
    // ------------------------------------------------------------------

    @Test
    @DisplayName("D1/D2：没有 recommendation/decision 依据时禁止创建提案，不留下提案行")
    void proposalWithoutProfessionalBasisIsRejected() {
        Fixture fixture = fixture("no-basis", 60);
        ProposalService service = new ProposalService();
        DomainError error = assertThrows(DomainError.class,
                () -> service.createScheduleWeightAdjustment(adjustment(fixture, 60, 62.5, 1)));
        assertTrue(error.getMessage().contains("[EVIDENCE_MISSING]"), error.getMessage());
        assertTrue(service.proposalsForDecision(fixture.decisionId()).isEmpty());
    }

    @Test
    @DisplayName("RC3：建议 62.5kg 却提案 75kg 时即使策略上限放宽也必须因超出允许范围拒绝")
    void recommendationRangeBlocksUnfoundedIncrease() {
        Fixture fixture = fixture("recommendation-range", 60);
        execute("UPDATE adaptive_policy SET max_change_per_cycle = 0.5 WHERE id = ?",
                fixture.policyId());
        String recommendationId = seedRecommendation(fixture.workoutUuid(), "卧推",
                RecommendationStatus.ACTIVE, Instant.now().plusSeconds(3600));
        rejected(fixture, "LOAD_OUT_OF_RANGE", adjustment(fixture, 60, 75, 1),
                ProposalBasis.recommendation(recommendationId));
    }

    @Test
    @DisplayName("D1/D2：建议依据必须可回读且 ACTIVE/未过期/主题一致；LEGACY 旁路被拒绝")
    void recommendationBasisMustBeRealAndMatch() {
        Fixture fixture = fixture("recommendation", 60);
        String validId = seedRecommendation(fixture.workoutUuid(), "卧推",
                RecommendationStatus.ACTIVE, Instant.now().plusSeconds(3600));
        ProposalService service = new ProposalService();
        String proposalId = service.createScheduleWeightAdjustment(
                adjustment(fixture, 60, 62.5, 1), ProposalBasis.recommendation(validId));
        ProposalRow row = proposalRow(proposalId);
        assertEquals("RECOMMENDATION", row.origin());
        assertEquals(validId, recommendationIdOf(row.evidenceJson()));

        Fixture unknown = fixture("recommendation-unknown", 60);
        rejected(unknown, "NOT_FOUND", adjustment(unknown, 60, 62.5, 1),
                ProposalBasis.recommendation("missing-recommendation"));

        Fixture expired = fixture("recommendation-expired", 60);
        String expiredId = seedRecommendation(expired.workoutUuid(), "卧推",
                RecommendationStatus.ACTIVE, Instant.now().minusSeconds(60));
        rejected(expired, "RECOMMENDATION_EXPIRED", adjustment(expired, 60, 62.5, 1),
                ProposalBasis.recommendation(expiredId));

        Fixture inactive = fixture("recommendation-inactive", 60);
        String inactiveId = seedRecommendation(inactive.workoutUuid(), "卧推",
                RecommendationStatus.ACCEPTED, Instant.now().plusSeconds(3600));
        rejected(inactive, "RECOMMENDATION_NOT_ACTIVE", adjustment(inactive, 60, 62.5, 1),
                ProposalBasis.recommendation(inactiveId));

        Fixture mismatch = fixture("recommendation-mismatch", 60);
        String mismatchId = seedRecommendation(mismatch.workoutUuid(), "深蹲",
                RecommendationStatus.ACTIVE, Instant.now().plusSeconds(3600));
        rejected(mismatch, "RECOMMENDATION_SUBJECT_MISMATCH", adjustment(mismatch, 60, 62.5, 1),
                ProposalBasis.recommendation(mismatchId));

        Fixture legacy = fixture("recommendation-legacy", 60);
        ProposalBasis legacyBasis = new ProposalBasis(null, null, 0,
                List.of("recommendation:some-id"), "", "legacy", ProposalService.ORIGIN_LEGACY, null);
        rejected(legacy, "EVIDENCE_MISSING", adjustment(legacy, 60, 62.5, 1), legacyBasis);
    }

    @Test
    @DisplayName("D1-D3：合法决策/目标/证据创建提案，basis 字段完整落库且 payload 保持旧结构")
    void validBasisPersistsAllFields() {
        Fixture fixture = fixture("valid", 60);
        ProposalService service = new ProposalService();
        String proposalId = service.createScheduleWeightAdjustment(adjustment(fixture, 60, 62.5, 1),
                basis(fixture));
        assertNotNull(proposalId);

        ProposalRow row = proposalRow(proposalId);
        assertEquals(ProposalStorage.STATE_AWAITING, row.state());
        assertEquals(fixture.decisionId(), row.decisionId());
        assertEquals(fixture.goalId(), row.goalId());
        assertEquals(GOAL_VERSION, row.goalRevision());
        assertEquals("[\"set:evidence-1\"]", row.evidenceJson());
        assertEquals(fixture.policyVersion(), row.policyVersion());
        assertEquals("ADAPTIVE_DECISION", row.origin());
        assertNull(row.parentProposalId());

        Map<String, Object> payload = SimpleJson.asObject(SimpleJson.parse(row.payloadJson()));
        assertEquals("SCHEDULE_WEIGHT_ADJUST", SimpleJson.string(payload, "kind"));
        assertEquals(fixture.workoutUuid(), SimpleJson.string(payload, "workoutUuid"));
        assertEquals(60.0, SimpleJson.number(payload, "fromWeightKg", -1), 1e-9);
        assertEquals(62.5, SimpleJson.number(payload, "toWeightKg", -1), 1e-9);
        assertFalse(payload.containsKey("origin"), "payload 保持旧 ScheduleAdjustment 结构");
        assertFalse(payload.containsKey("decisionId"), "payload 不掺入归属字段");

        assertTrue(service.activeProposalForDecision(fixture.decisionId()).isPresent());
        assertEquals(1, service.proposalsForDecision(fixture.decisionId()).size());
        assertEquals(60.0, exerciseWeight(fixture.workoutUuid()), 1e-9, "创建提案不改日程");
    }

    @Test
    @DisplayName("D2：目标 revision 过期（goal_version 已前移）拒绝创建")
    void staleGoalRevisionIsRejected() {
        Fixture fixture = fixture("stale-goal", 60);
        execute("UPDATE adaptive_goal SET goal_version = 3 WHERE id = ?", fixture.goalId());
        rejected(fixture, "GOAL_REVISION_STALE", adjustment(fixture, 60, 62.5, 1), basis(fixture));
    }

    @Test
    @DisplayName("D1：决策动作不是 PROPOSE_CHANGE 拒绝创建")
    void nonProposableDecisionIsRejected() {
        Fixture fixture = fixture("non-proposable", 60);
        execute("UPDATE decision_event SET action = 'HOLD' WHERE id = ?", fixture.decisionId());
        rejected(fixture, "DECISION_NOT_PROPOSABLE", adjustment(fixture, 60, 62.5, 1), basis(fixture));
    }

    @Test
    @DisplayName("D1：目标不是 ACTIVE 拒绝创建")
    void inactiveGoalIsRejected() {
        Fixture fixture = fixture("inactive-goal", 60);
        execute("UPDATE adaptive_goal SET state = 'PAUSED' WHERE id = ?", fixture.goalId());
        rejected(fixture, "GOAL_NOT_ACTIVE", adjustment(fixture, 60, 62.5, 1), basis(fixture));
    }

    @Test
    @DisplayName("D1：决策与提案都没有可追溯证据时拒绝创建")
    void missingEvidenceIsRejected() {
        Fixture fixture = fixture("no-evidence", 60);
        execute("UPDATE decision_event SET evidence_json = '[]', finding_ids_json = '[]',"
                + " baseline_id = NULL WHERE id = ?", fixture.decisionId());
        ProposalBasis noEvidence = new ProposalBasis(fixture.decisionId(), fixture.goalId(),
                GOAL_VERSION, List.of(), fixture.policyVersion(), "无证据", "ADAPTIVE_DECISION", null);
        rejected(fixture, "EVIDENCE_MISSING", adjustment(fixture, 60, 62.5, 1), noEvidence);
    }

    @Test
    @DisplayName("D3：同一决策已有待确认提案时拒绝重复创建（幂等提示）")
    void duplicateActiveProposalIsRejected() {
        Fixture fixture = fixture("duplicate", 60);
        ProposalService service = new ProposalService();
        service.createScheduleWeightAdjustment(adjustment(fixture, 60, 62.5, 1), basis(fixture));
        rejected(fixture, "DUPLICATE_ACTIVE_PROPOSAL", adjustment(fixture, 60, 61, 1), basis(fixture));
        assertEquals(1, service.proposalsForDecision(fixture.decisionId()).size());
    }

    @Test
    @DisplayName("D3：决策置信低于策略要求时拒绝创建")
    void lowConfidenceIsRejected() {
        Fixture fixture = fixture("confidence", 60);
        execute("UPDATE decision_event SET confidence = 'LOW' WHERE id = ?", fixture.decisionId());
        rejected(fixture, "CONFIDENCE_TOO_LOW", adjustment(fixture, 60, 62.5, 1), basis(fixture));
    }

    @Test
    @DisplayName("D3：变化幅度超过 max_change_per_cycle 时拒绝创建")
    void changeOverLimitIsRejected() {
        Fixture fixture = fixture("change-limit", 60);
        rejected(fixture, "CHANGE_LIMIT_EXCEEDED", adjustment(fixture, 60, 64, 1), basis(fixture));
    }

    @Test
    @DisplayName("D3：max_change_per_cycle<=0 视为禁止变化")
    void nonPositiveChangeLimitDisallowsChange() {
        Fixture fixture = fixture("zero-limit", 60);
        execute("UPDATE adaptive_policy SET max_change_per_cycle = 0 WHERE id = ?", fixture.policyId());
        rejected(fixture, "POLICY_DISALLOWS_CHANGE", adjustment(fixture, 60, 60.5, 1), basis(fixture));
    }

    @Test
    @DisplayName("D3：策略白名单不含 PROPOSE_CHANGE 时拒绝创建")
    void policyAllowlistDisallowsChange() {
        Fixture fixture = fixture("allowlist", 60);
        execute("UPDATE adaptive_policy SET allowed_actions_json = '[\"HOLD\"]' WHERE id = ?",
                fixture.policyId());
        rejected(fixture, "POLICY_DISALLOWS_CHANGE", adjustment(fixture, 60, 62.5, 1), basis(fixture));
    }

    @Test
    @DisplayName("D3：护栏 JSON 损坏 fail-closed 拒绝任何变化")
    void malformedGuardrailsFailClosed() {
        Fixture fixture = fixture("guardrail", 60);
        execute("UPDATE adaptive_policy SET guardrails_json = '{broken' WHERE id = ?", fixture.policyId());
        rejected(fixture, "GUARDRAIL_MALFORMED", adjustment(fixture, 60, 62.5, 1), basis(fixture));
    }

    @Test
    @DisplayName("D3：提案方向与决策建议方向不一致时拒绝创建")
    void directionMismatchIsRejected() {
        Fixture fixture = fixture("direction", 60);
        execute("UPDATE decision_event SET suggested_direction = 'DOWN' WHERE id = ?",
                fixture.decisionId());
        rejected(fixture, "DIRECTION_MISMATCH", adjustment(fixture, 60, 62.5, 1), basis(fixture));
    }

    @Test
    @DisplayName("D3：HOLD 决策不允许生成变化提案")
    void holdDecisionIsRejected() {
        Fixture fixture = fixture("hold", 60);
        execute("UPDATE decision_event SET suggested_direction = 'HOLD' WHERE id = ?",
                fixture.decisionId());
        rejected(fixture, "DIRECTION_MISMATCH", adjustment(fixture, 60, 62.5, 1), basis(fixture));
    }

    @Test
    @DisplayName("D3：决策超过 14 天视为过期")
    void staleDecisionIsRejected() {
        Fixture fixture = fixture("stale-decision", 60);
        execute("UPDATE decision_event SET created_at = ? WHERE id = ?",
                Instant.now().minus(15, ChronoUnit.DAYS).toString(), fixture.decisionId());
        rejected(fixture, "STALE_DECISION", adjustment(fixture, 60, 62.5, 1), basis(fixture));
    }

    @Test
    @DisplayName("D1：旧签名不再允许无依据提案，日程保持原值")
    void legacySignatureWithoutRecommendationIsRejected() {
        String workoutUuid = seedWorkout("旧路径" + System.nanoTime(), LocalDate.now().plusDays(4),
                "旧路径日", List.of(new ExerciseSeed("卧推", 50, 3, 8)), "PLANNED");
        ProposalService service = new ProposalService();
        DomainError error = assertThrows(DomainError.class,
                () -> service.createScheduleWeightAdjustment(
                        new ScheduleAdjustment(workoutUuid, "卧推", 50, 52.5, 1, null)));
        assertTrue(error.getMessage().contains("[EVIDENCE_MISSING]"), error.getMessage());
        assertTrue(service.listByState(ProposalStorage.STATE_AWAITING, 10).isEmpty(),
                "无依据提案不得落库");
        assertEquals(50.0, exerciseWeight(workoutUuid), 1e-9);
        assertEquals(1, workoutRevision(workoutUuid));
    }

    // ------------------------------------------------------------------
    // D4：审计与实际结果一致
    // ------------------------------------------------------------------

    @Test
    @DisplayName("D4：APPLIED 后重复 apply 返回 ALREADY_APPLIED，APPLY_PROPOSAL 审计只有一条")
    void repeatedApplyIsIdempotentAndAuditedOnce() {
        Fixture fixture = fixture("apply-once", 60);
        ProposalService service = new ProposalService();
        String proposalId = service.createScheduleWeightAdjustment(adjustment(fixture, 60, 62.5, 1),
                basis(fixture));

        ApplyOutcome first = service.apply(proposalId);
        assertEquals(ApplyStatus.APPLIED, first.status());
        assertEquals(Long.valueOf(2), first.newRevision());
        assertEquals(1, auditCount(proposalId, "APPLY_PROPOSAL"), "真正应用写一条审计");
        assertEquals(62.5, exerciseWeight(fixture.workoutUuid()), 1e-9);
        assertEquals(2, workoutRevision(fixture.workoutUuid()));
        assertEquals(ProposalStorage.STATE_APPLIED, proposalRow(proposalId).state());

        ApplyOutcome again = service.apply(proposalId);
        assertEquals(ApplyStatus.ALREADY_APPLIED, again.status());
        assertEquals(Long.valueOf(2), again.newRevision());
        assertEquals(1, auditCount(proposalId, "APPLY_PROPOSAL"), "幂等确认不重复写审计");
        assertEquals(62.5, exerciseWeight(fixture.workoutUuid()), 1e-9, "幂等确认不重复改业务数据");
    }

    @Test
    @DisplayName("D4：revision 冲突时提案标记 CONFLICT、写冲突审计且业务重量/revision 不变")
    void conflictIsMarkedWithoutBusinessWrite() {
        Fixture fixture = fixture("conflict", 60);
        ProposalService service = new ProposalService();
        String proposalId = service.createScheduleWeightAdjustment(adjustment(fixture, 60, 62.5, 1),
                basis(fixture));
        // 模拟用户在别处修改了日程：revision 1 -> 2
        execute("UPDATE planned_workout SET revision = revision + 1 WHERE uuid = ?",
                fixture.workoutUuid());

        ApplyOutcome outcome = service.apply(proposalId);
        assertEquals(ApplyStatus.CONFLICT, outcome.status());
        assertEquals(ProposalStorage.STATE_CONFLICT, proposalRow(proposalId).state());
        assertEquals(60.0, exerciseWeight(fixture.workoutUuid()), 1e-9, "冲突不覆盖业务数据");
        assertEquals(2, workoutRevision(fixture.workoutUuid()), "冲突不递增 revision");
        assertEquals(1, auditCount(proposalId, "PROPOSAL_CONFLICT"));
        assertEquals(0, auditCount(proposalId, "APPLY_PROPOSAL"), "失败不得写成功审计");
        DomainError error = assertThrows(DomainError.class, () -> service.accept(proposalId));
        assertEquals(DomainError.Code.CONFLICT, error.getCode());
    }

    @Test
    @DisplayName("D4：apply 不存在的提案返回 NOT_FOUND 且不写任何成功审计")
    void applyMissingProposalReturnsNotFound() {
        String missing = UUID.randomUUID().toString();
        ApplyOutcome outcome = new ProposalService().apply(missing);
        assertEquals(ApplyStatus.NOT_FOUND, outcome.status());
        assertEquals(0, auditCount(missing, "APPLY_PROPOSAL"));
    }

    // ------------------------------------------------------------------
    // D5：反向调整
    // ------------------------------------------------------------------

    @Test
    @DisplayName("D5：反向提案创建后日程不变；确认后重量回原值且审计记录 REVERSAL 来源")
    void reversalIsIndependentUntilConfirmed() {
        Fixture fixture = fixture("reversal", 60);
        ProposalService service = new ProposalService();
        String originalId = service.createScheduleWeightAdjustment(
                adjustment(fixture, 60, 62.5, 1), basis(fixture));
        assertEquals(ApplyStatus.APPLIED, service.apply(originalId).status());
        assertEquals(62.5, exerciseWeight(fixture.workoutUuid()), 1e-9);
        int revisionAfterApply = workoutRevision(fixture.workoutUuid());
        assertEquals(2, revisionAfterApply);

        ProposalView original = service.view(originalId).orElseThrow();
        String reversalId = service.createReversal(original, revisionAfterApply, basis(fixture));
        assertNotNull(reversalId);

        // 创建反向提案不写业务数据
        assertEquals(62.5, exerciseWeight(fixture.workoutUuid()), 1e-9,
                "反向提案创建后日程重量不变");
        assertEquals(2, workoutRevision(fixture.workoutUuid()), "反向提案创建后 revision 不变");
        ProposalRow reversalRow = proposalRow(reversalId);
        assertEquals(ProposalStorage.STATE_AWAITING, reversalRow.state());
        assertEquals("REVERSAL", reversalRow.origin());
        assertEquals(originalId, reversalRow.parentProposalId());
        assertEquals(fixture.decisionId(), reversalRow.decisionId());
        Map<String, Object> payload = SimpleJson.asObject(SimpleJson.parse(reversalRow.payloadJson()));
        assertEquals(62.5, SimpleJson.number(payload, "fromWeightKg", -1), 1e-9, "from 取当前日程重量");
        assertEquals(60.0, SimpleJson.number(payload, "toWeightKg", -1), 1e-9, "to 取原提案 fromWeightKg");
        assertEquals(2, (long) SimpleJson.number(payload, "expectedRevision", -1));

        ApplyOutcome applied = service.apply(reversalId);
        assertEquals(ApplyStatus.APPLIED, applied.status());
        assertEquals(60.0, exerciseWeight(fixture.workoutUuid()), 1e-9, "确认后重量回到原值");
        assertEquals(3, workoutRevision(fixture.workoutUuid()));
        String afterJson = auditAfterJson(reversalId, "APPLY_PROPOSAL");
        assertNotNull(afterJson);
        assertTrue(afterJson.contains("\"origin\":\"REVERSAL\""), "审计记录来源：" + afterJson);
        assertTrue(afterJson.contains("\"parentProposalId\":\"" + originalId + "\""),
                "审计记录父提案：" + afterJson);
    }

    @Test
    @DisplayName("D5：反向提案仍要求决策/目标/证据，证据为空拒绝创建")
    void reversalStillRequiresEvidence() {
        Fixture fixture = fixture("reversal-evidence", 60);
        ProposalService service = new ProposalService();
        String originalId = service.createScheduleWeightAdjustment(
                adjustment(fixture, 60, 62.5, 1), basis(fixture));
        service.apply(originalId);
        ProposalView original = service.view(originalId).orElseThrow();
        ProposalBasis noEvidence = new ProposalBasis(fixture.decisionId(), fixture.goalId(),
                GOAL_VERSION, List.of(), fixture.policyVersion(), "无证据", "ADAPTIVE_DECISION", null);
        DomainError error = assertThrows(DomainError.class,
                () -> service.createReversal(original, 2, noEvidence));
        assertTrue(error.getMessage().contains("[EVIDENCE_MISSING]"), error.getMessage());
    }

    // ------------------------------------------------------------------
    // UI 选择器
    // ------------------------------------------------------------------

    @Test
    @DisplayName("UI 选择器：upcomingWorkouts 返回当前重量/组数/次数且排除 CANCELED，workout 按 uuid 读取")
    void upcomingWorkoutsExposeCurrentPrescription() {
        String planName = "选择器" + System.nanoTime();
        LocalDate today = LocalDate.now();
        String plannedUuid = seedWorkout(planName, today, "今日推力",
                List.of(new ExerciseSeed("卧推", 60, 3, 8), new ExerciseSeed("划船", 40, 4, 10)),
                "PLANNED");
        String laterUuid = seedWorkout(planName, today.plusDays(9), "下周拉日",
                List.of(new ExerciseSeed("硬拉", 100, 5, 5)), "PLANNED");
        String canceledUuid = seedWorkout(planName, today.plusDays(1), "取消日",
                List.of(new ExerciseSeed("深蹲", 80, 3, 6)), "CANCELED");

        ProposalService service = new ProposalService();
        List<WorkoutChoice> upcoming = service.upcomingWorkouts(today, 50);
        WorkoutChoice first = upcoming.stream()
                .filter(choice -> plannedUuid.equals(choice.workoutUuid()))
                .findFirst().orElseThrow(() -> new AssertionError("应返回今日日程"));
        assertEquals("今日推力", first.name());
        assertEquals(today.toString(), first.date());
        assertEquals(1, first.revision());
        assertEquals(2, first.exercises().size());
        ExerciseChoice bench = first.exercises().stream()
                .filter(item -> "卧推".equals(item.exerciseName())).findFirst().orElseThrow();
        assertEquals(60.0, bench.currentWeightKg(), 1e-9);
        assertEquals(3, bench.plannedSets());
        assertEquals(8, bench.reps());
        assertTrue(upcoming.stream().anyMatch(choice -> laterUuid.equals(choice.workoutUuid())));
        assertFalse(upcoming.stream().anyMatch(choice -> canceledUuid.equals(choice.workoutUuid())),
                "CANCELED 日程不应出现在待调整选择器");

        assertEquals(plannedUuid, service.upcomingWorkouts(today, 1).get(0).workoutUuid(),
                "limit 生效且从 from 当天开始排序");
        assertEquals(2, service.workout(plannedUuid).orElseThrow().exercises().size());
        assertTrue(service.workout("不存在-" + UUID.randomUUID()).isEmpty());
    }
}
