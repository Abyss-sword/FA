package application.adaptive;

import application.ProposalService;
import application.analysis.core.GoalMetricCatalog;
import application.planning.PlanSnapshotCodec;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import storage.Database;
import storage.DatabaseTrainingPlanStorage;
import storage.TrainingSessionStorage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * 3.3 硬化验收场景夹具：合成纵向训练数据 + 真实临时 SQLite 辅助。
 *
 * <p>只服务于 {@code test/application/adaptive/**}；不修改 src，不写真实数据目录。</p>
 */
final class AdaptiveScenarioFixtures {

    static final String PROFILE = Database.DEFAULT_PROFILE_ID;
    static final String BENCH = "卧推";

    private AdaptiveScenarioFixtures() {
    }

    // ------------------------------------------------------------------
    // 训练数据
    // ------------------------------------------------------------------

    static TrainingSet completedSet(double weightKg, int reps) {
        TrainingSet set = new TrainingSet(weightKg, reps);
        set.setState(TrainingSet.STATE_COMPLETED);
        set.setUuid(UUID.randomUUID().toString());
        set.setRpe(8.0);
        return set;
    }

    static TrainingSet warmupSet(double weightKg, int reps) {
        TrainingSet set = completedSet(weightKg, reps);
        set.setWarmup(true);
        return set;
    }

    static TrainingSet plannedSet(double weightKg, int reps) {
        TrainingSet set = new TrainingSet(weightKg, reps);
        set.setState(TrainingSet.STATE_PLANNED);
        set.setUuid(UUID.randomUUID().toString());
        return set;
    }

    static TrainingSession workoutSession(String tag, LocalDate date, double weightKg, int reps, int setCount) {
        List<TrainingSet> sets = java.util.stream.IntStream.range(0, Math.max(1, setCount))
                .mapToObj(index -> completedSet(weightKg, reps)).toList();
        return session(tag, date, sets);
    }

    /** 用预制组构造会话；record RPE=8，避免把未知 RPE 混进质量标记。 */
    static TrainingSession session(String tag, LocalDate date, List<TrainingSet> sets) {
        TrainingSession session = new TrainingSession(date, tag);
        session.setClientId("adaptive-scenario-" + UUID.randomUUID());
        session.setEndedAt(date.atTime(23, 59).atZone(java.time.ZoneId.systemDefault())
                .toInstant().toString());
        session.addRecord(new TrainingRecord(benchExercise(), sets, 8.0, 0.0));
        return session;
    }

    /** 保存到真实临时 SQLite 并挂到内存计划上（分析服务读计划对象）。 */
    static void save(TrainingPlan plan, TrainingSession session) {
        if (session.getSourceWorkoutUuid() == null || session.getSourceWorkoutUuid().isBlank()) {
            try {
                service.PlannedWorkoutStore.loadScheduled(plan.getName()).stream()
                        .filter(workout -> session.getDate().equals(workout.date()))
                        .findFirst().ifPresent(workout -> {
                            session.setSourceWorkoutUuid(workout.uuid());
                            session.setSourcePrescriptionRevision((int) workout.revision());
                        });
            } catch (RuntimeException ignored) {
            }
        }
        new TrainingSessionStorage().saveSession(plan, session);
        plan.addSession(session);
    }

    /** 生成 6–8 周、每周 1 次的纵向数据；weights 从旧到新。 */
    static void addWeeklyHistory(TrainingPlan plan, LocalDate today, double[] weights,
                                 int reps, int setCount) {
        for (int i = 0; i < weights.length; i++) {
            LocalDate date = today.minusWeeks(weights.length - 1L - i);
            save(plan, workoutSession("第" + (i + 1) + "周", date, weights[i], reps, setCount));
        }
    }

    static TrainingPlan planWithBench(String name) {
        TrainingPlan plan = new TrainingPlan(name);
        plan.addExercise(benchExercise());
        new DatabaseTrainingPlanStorage().savePlanDefinition(plan);
        return plan;
    }

    private static Exercise benchExercise() {
        return new Exercise(BENCH, MuscleGroup.CHEST, ExerciseType.WEIGHTED);
    }

    // ------------------------------------------------------------------
    // 目标 / 基线 / 策略
    // ------------------------------------------------------------------

    static GoalState goal(String id, String goalType, String metricId, String scope, String direction,
                          Double targetValue, Double minMeaningfulChange,
                          Double rangeLow, Double rangeHigh) {
        return new GoalState(id, PROFILE, goalType, metricId, direction, scope, targetValue, 8,
                "{}", 1, "STEADY", "ACTIVE", 1, Instant.now().toString(), null,
                GoalMetricCatalog.unitOf(metricId), rangeLow, rangeHigh, minMeaningfulChange,
                GoalState.ACHIEVEMENT_NOT_STARTED, null);
    }

    static PersonalBaseline baseline(String id, GoalState goal, String metricId, String scope,
                                     double value, int samples) {
        return new PersonalBaseline(id, goal.profileId(), scope, metricId, value,
                GoalMetricCatalog.unitOf(metricId),
                LocalDate.now().minusDays(28).toString(), LocalDate.now().minusDays(2).toString(),
                Math.max(1, samples), Math.max(1, samples), "ANALYSIS_DATASET",
                AdaptiveDecisionService.ALGORITHM_VERSION, "FULL", List.of(), null,
                List.of("session:fixture"), Instant.now().toString(), goal.id(), goal.revision(),
                "dataset-fixture");
    }

    static AdaptivePolicy policy(String id, String goalType, double maxChangePerCycle,
                                 int minCooldownDays) {
        return new AdaptivePolicy(id, PROFILE, "3.3", goalType,
                List.of(AdaptiveDecisionService.ACTION_COLLECT, AdaptiveDecisionService.ACTION_WAIT,
                        AdaptiveDecisionService.ACTION_REVIEW, AdaptiveDecisionService.ACTION_HOLD,
                        AdaptiveDecisionService.ACTION_PROPOSE),
                "{\"maxWeightIncreasePct\":5,\"minEffectiveSessionsForChange\":2}",
                maxChangePerCycle, minCooldownDays, "LOW", true, Instant.now().toString(), 28);
    }

    static AdaptivePolicy withMaxChange(AdaptivePolicy source, double maxChangePerCycle) {
        return new AdaptivePolicy(source.id(), source.profileId(), source.version(), source.goalType(),
                source.allowedActions(), source.guardrailsJson(), maxChangePerCycle,
                source.minCooldownDays(), source.requiredConfidence(), source.enabled(),
                source.createdAt(), source.evaluationWindowDays());
    }

    // ------------------------------------------------------------------
    // 提案日程 / 结果窗口
    // ------------------------------------------------------------------

    /** 写入一条真实 planned_workout（带处方 JSON 与乐观锁 revision），返回稳定 uuid。 */
    static String seedWorkout(String planName, LocalDate date, String exerciseName,
                              double weightKg, long revision) {
        return seedWorkout(planName, date, exerciseName, weightKg, 8, revision);
    }

    static String seedWorkout(String planName, LocalDate date, String exerciseName,
                              double weightKg, int reps, long revision) {
        String uuid = UUID.randomUUID().toString();
        String prescription = PlanSnapshotCodec.encodeWorkout(new PlanSnapshotCodec.WorkoutPrescription(
                null, planName, "提案日", "push", null,
                List.of(new PlanSnapshotCodec.ExercisePrescription(exerciseName, "CHEST", "WEIGHTED",
                        List.of(new PlanSnapshotCodec.SetPrescription(weightKg, reps, 8.0, 2.0, 90,
                                false, false))))));
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO planned_workout(plan_name, workout_date, name, focus,"
                            + " prescription_json, state, revision, uuid)"
                            + " VALUES (?,?,?,?,?,?,?,?)")) {
                ps.setString(1, planName);
                ps.setDate(2, java.sql.Date.valueOf(date));
                ps.setString(3, "提案日");
                ps.setString(4, "push");
                ps.setString(5, prescription);
                ps.setString(6, "PLANNED");
                ps.setLong(7, revision);
                ps.setString(8, uuid);
                ps.executeUpdate();
            }
            return null;
        }, "写入提案测试日程失败");
        return uuid;
    }

    static ProposalService.WorkoutChoice workout(String workoutUuid) {
        return new ProposalService().workout(workoutUuid)
                .orElseThrow(() -> new IllegalStateException("测试日程不存在：" + workoutUuid));
    }

    /**
     * 把结果评价窗口改成已结束（同时改 follow_up_end/observed_window_start/observed_window_end）。
     * 生产代码只在窗口到期后评估；这里用 SQL 模拟时间推进。
     */
    static void shiftOutcomeWindow(String decisionId, LocalDate start, LocalDate end) {
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE outcome_evaluation SET follow_up_end=?, observed_window_start=?,"
                            + " observed_window_end=?, execution_deadline=? WHERE decision_id=?")) {
                ps.setString(1, end.toString());
                ps.setString(2, start.toString());
                ps.setString(3, end.toString());
                ps.setString(4, end.plusDays(AdaptiveDecisionService.EXECUTION_GRACE_DAYS).toString());
                ps.setString(5, decisionId);
                ps.executeUpdate();
            }
            return null;
        }, "调整结果评价窗口失败");
    }

    static void setConfounders(String decisionId, String confoundersJson) {
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE outcome_evaluation SET confounders_json=? WHERE decision_id=?")) {
                ps.setString(1, confoundersJson);
                ps.setString(2, decisionId);
                ps.executeUpdate();
            }
            return null;
        }, "写入混杂因素失败");
    }

    static int countAudit(String action) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT COUNT(*) FROM audit_event WHERE action=?")) {
            ps.setString(1, action);
            try (var rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException("读取审计事件失败", e);
        }
    }

    static int countOldLegacyProposals(String decisionId) {
        return new ProposalService().proposalsForDecision(decisionId).size();
    }
}
