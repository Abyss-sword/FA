package application;

import application.analysis.core.AnalysisDataset;
import application.analysis.core.UnifiedAnalysisService;
import intelligence.ComparableSession;
import intelligence.FeatureService;
import intelligence.LoadRecoveryService;
import intelligence.PrescriptionInput;
import intelligence.ProgressionDecision;
import intelligence.ProgressionEngine;
import intelligence.Recommendation;
import intelligence.RecommendationService;
import intelligence.RecommendationStatus;
import model.TrainingPlan;
import service.PlannedWorkoutStore;
import storage.RecommendationStorage;
import util.SimpleJson;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * M2 建议协调器：把 ALG-01~03 的进阶/负荷结论生成为可追踪建议，并为进阶建议创建「日程重量调整」提案。
 *
 * <p>只生成建议与提案（AWAITING_CONFIRMATION），不自动改计划；用户确认后由
 * {@link ProposalService#accept(String)} 单事务应用并写审计。负荷/恢复建议不生成提案。
 * 生成前做去重（同类型 + 同 subjectId + 同结论的 ACTIVE 建议不重复创建）。
 */
public final class RecommendationCoordinator {

    /** 一次生成的统计。 */
    public record GenerationReport(int progressionCreated, int loadRecoveryCreated,
                                   int skippedDuplicates, int skippedNoAction) {
    }

    /** UI 展示用：建议 + 可选提案 id。 */
    public record ActiveRecommendation(Recommendation recommendation, String proposalId) {
        public boolean hasProposal() {
            return proposalId != null && !proposalId.isBlank();
        }
    }

    private static final String LOAD_RECOVERY_SUBJECT = "profile";

    private final ProposalService proposalService;
    private final StoredRecommendationRepository repository;
    private final RecommendationService recommendationService;
    private final FeatureService featureService;
    private final ProgressionEngine progressionEngine;
    private final LoadRecoveryService loadRecoveryService;

    public RecommendationCoordinator() {
        this(new ProposalService(), new StoredRecommendationRepository(), new RecommendationService(),
                new FeatureService(), new ProgressionEngine(), new LoadRecoveryService());
    }

    public RecommendationCoordinator(ProposalService proposalService,
                                     StoredRecommendationRepository repository,
                                     RecommendationService recommendationService,
                                     FeatureService featureService,
                                     ProgressionEngine progressionEngine,
                                     LoadRecoveryService loadRecoveryService) {
        this.proposalService = proposalService == null ? new ProposalService() : proposalService;
        this.repository = repository == null ? new StoredRecommendationRepository() : repository;
        this.recommendationService = recommendationService == null
                ? new RecommendationService() : recommendationService;
        this.featureService = featureService == null ? new FeatureService() : featureService;
        this.progressionEngine = progressionEngine == null ? new ProgressionEngine() : progressionEngine;
        this.loadRecoveryService = loadRecoveryService == null
                ? new LoadRecoveryService() : loadRecoveryService;
    }

    /**
     * 为未来 {@code horizonDays} 天内的日程生成建议：进阶（可执行提案）+ 负荷/恢复（只读描述）。
     * 只对已确认的 PLANNED 日程生成；不修改任何日程或训练数据。
     */
    public GenerationReport generate(TrainingPlan plan, LocalDate today, int horizonDays) {
        if (plan == null) {
            throw new DomainError(DomainError.Code.INVALID, "训练计划不能为空");
        }
        LocalDate from = today == null ? LocalDate.now() : today;
        LocalDate to = from.plusDays(Math.max(1, horizonDays));
        AnalysisDataset dataset = new UnifiedAnalysisService().dataset(plan);
        TrainingPlan analysisPlan = dataset.effectivePlan(plan);
        String profileExperience = null;
        String profileGoal = null;
        String profileTrainingGoal = null;
        try {
            application.profile.FitnessProfile profile = application.profile.FitnessProfileStore.load();
            if (profile != null) {
                profileExperience = profile.experience();
                profileTrainingGoal = profile.trainingGoal() == null
                        ? null : profile.trainingGoal().name();
                if (profile.nutrition() != null && profile.nutrition().goal() != null) {
                    profileGoal = profile.nutrition().goal().name();
                }
            }
        } catch (RuntimeException ignored) {
            // 档案缺失/损坏时使用默认参数，不阻断建议生成
        }
        String cyclePhase = null;
        try {
            if (plan.getUuid() != null) {
                var active = new application.planning.CycleService().listCycles(plan.getUuid()).stream()
                        .filter(cycle -> storage.CycleStorage.STATUS_ACTIVE.equals(cycle.status()))
                        .findFirst().orElse(null);
                if (active != null) {
                    var phase = intelligence.CyclePhaseResolver.resolve(active.name(),
                            active.focus(), active.weeks(), active.startDate(), from);
                    cyclePhase = phase.phase();
                }
            }
        } catch (RuntimeException ignored) {
            // 周期缺失不影响建议
        }
        List<ScheduledRow> rows = scheduleRows(plan.getName(), from, to);
        Map<LocalDate, PlannedWorkoutStore.PlannedWorkout> byDate = plannedByDate(plan);
        Set<String> activeKeys = activeKeys();
        int progressionCreated = 0;
        int skippedDuplicates = 0;
        int skippedNoAction = 0;
        for (ScheduledRow row : rows) {
            PlannedWorkoutStore.PlannedWorkout workout = byDate.get(row.date());
            if (workout == null || workout.exercises() == null) {
                continue;
            }
            for (PlannedWorkoutStore.PlannedExercise exercise : workout.exercises()) {
                if (exercise == null || exercise.name() == null || exercise.name().isBlank()
                        || exercise.weight() <= 0 || exercise.reps() <= 0 || exercise.sets() <= 0) {
                    skippedNoAction++;
                    continue;
                }
                List<ComparableSession> history = featureService.comparableHistory(analysisPlan, exercise.name());
                List<ComparableSession> recent = featureService.recentSessions(history, 2);
                Double targetRir = exercise.rpe() > 0 && exercise.rpe() <= 10
                        ? 10 - exercise.rpe() : null;
                boolean historyHasRir = history.stream().anyMatch(session -> session.workingSets().stream()
                        .anyMatch(set -> set.rir() != null));
                var equipmentProfile = intelligence.ExerciseEquipmentResolver.resolve(exercise.name());
                intelligence.ProgressionParameterResolver.Parameters personalized =
                        intelligence.ProgressionParameterResolver.resolve(profileExperience,
                                profileTrainingGoal, cyclePhase, equipmentProfile.equipment(),
                                equipmentProfile.minimumIncrementKg(), targetRir,
                                exercise.weight(), 2.5,
                                intelligence.ProgressionRule.DOUBLE_PROGRESSION, false,
                                historyHasRir, recent.size());
                PrescriptionInput prescription = new PrescriptionInput(exercise.sets(),
                        exercise.reps(), exercise.reps(), exercise.weight(), targetRir,
                        personalized.loadStepKg(), personalized.rule(), personalized.requireRir(),
                        personalized.loadStepKg());
                ProgressionDecision decision = progressionEngine.decide(prescription, recent);
                if (decision == null || decision.decision() != ProgressionDecision.Decision.PROPOSE_INCREASE
                        || decision.suggestedLoadKg() == null
                        || Math.abs(decision.suggestedLoadKg() - exercise.weight()) < 1e-9) {
                    skippedNoAction++;
                    continue;
                }
                String subjectId = row.uuid() + "|" + exercise.name();
                String key = "PROGRESSION|" + subjectId + "|" + decision.decision().name();
                if (activeKeys.contains(key)) {
                    skippedDuplicates++;
                    continue;
                }
                Recommendation recommendation = recommendationService.forProgression(subjectId, decision)
                        .withId(UUID.randomUUID().toString())
                        .withParameter(intelligence.RecommendationParameter.forLoad(
                                exercise.name(), exercise.weight(), decision.suggestedLoadKg(),
                                personalized.loadStepKg()));
                // 提案校验必须回读到真实建议行：先保存 ACTIVE 建议，再创建提案并回挂 proposalId。
                repository.save(recommendation, null);
                try {
                    String proposalId = proposalService.createScheduleWeightAdjustment(
                            new ProposalService.ScheduleAdjustment(row.uuid(), exercise.name(),
                                    exercise.weight(), decision.suggestedLoadKg(), row.revision(),
                                    recommendation.id()));
                    repository.save(recommendation, proposalId);
                    activeKeys.add(key);
                    progressionCreated++;
                } catch (DomainError conflict) {
                    if (conflict.getCode() == DomainError.Code.CONFLICT
                            || conflict.getCode() == DomainError.Code.NOT_FOUND) {
                        // 日程已变/已不存在：建议不能继续显示为可操作，标记替代而不是留 ACTIVE 孤儿。
                        repository.updateStatus(recommendation.id(),
                                RecommendationStatus.SUPERSEDED);
                        skippedNoAction++;
                    } else {
                        repository.updateStatus(recommendation.id(),
                                RecommendationStatus.SUPERSEDED);
                        throw conflict;
                    }
                }
            }
        }
        int loadCreated = createLoadRecoveryRecommendation(analysisPlan, from, activeKeys);
        return new GenerationReport(progressionCreated, loadCreated, skippedDuplicates, skippedNoAction);
    }

    private int createLoadRecoveryRecommendation(TrainingPlan plan, LocalDate today, Set<String> activeKeys) {
        LocalDateTime now = LocalDateTime.now();
        LocalDate end = today == null ? LocalDate.now() : today;
        LoadRecoveryService.AcwrDescription acwr = loadRecoveryService.acwr(plan, end);
        LoadRecoveryService.RecoveryHints hints = loadRecoveryService.recoveryHints(plan, now,
                LoadRecoveryService.SubjectiveState.empty());
        Recommendation recommendation = recommendationService.forLoadRecovery(LOAD_RECOVERY_SUBJECT,
                acwr, hints);
        String key = "LOAD_RECOVERY|" + LOAD_RECOVERY_SUBJECT + "|" + recommendation.decision();
        if (activeKeys.contains(key)) {
            return 0;
        }
        repository.save(recommendation.withId(UUID.randomUUID().toString()), null);
        return 1;
    }

    /** 当前 ACTIVE 建议（按创建时间倒序）。 */
    public List<ActiveRecommendation> listActive() {
        List<ActiveRecommendation> result = new ArrayList<>();
        for (RecommendationStorage.StoredRecommendation row : repository.storage().active(50)) {
            Recommendation parsed = StoredRecommendationRepository.parse(row);
            if (parsed != null) {
                result.add(new ActiveRecommendation(parsed, row.proposalId()));
            }
        }
        return result;
    }

    /** 确认并应用提案；返回更新后的日程 revision。 */
    public ProposalService.AcceptResult accept(String proposalId) {
        return proposalService.accept(proposalId);
    }

    /** 忽略提案（建议同时标记 REJECTED）；无提案的独立建议直接 DISMISSED。 */
    public void dismiss(String proposalId, String recommendationId) {
        if (proposalId != null && !proposalId.isBlank()) {
            proposalService.reject(proposalId);
            return;
        }
        if (recommendationId != null && !recommendationId.isBlank()) {
            repository.updateStatus(recommendationId, RecommendationStatus.REJECTED);
        }
    }

    public Optional<ProposalService.ProposalView> proposalView(String proposalId) {
        return proposalService.view(proposalId);
    }

    private Set<String> activeKeys() {
        Set<String> keys = new TreeSet<>();
        for (RecommendationStorage.StoredRecommendation row : repository.storage().active(200)) {
            Recommendation parsed = StoredRecommendationRepository.parse(row);
            if (parsed != null) {
                keys.add(parsed.type().name() + "|" + parsed.subjectId() + "|" + parsed.decision());
            }
        }
        return keys;
    }

    private static Map<LocalDate, PlannedWorkoutStore.PlannedWorkout> plannedByDate(TrainingPlan plan) {
        Map<LocalDate, PlannedWorkoutStore.PlannedWorkout> map = new LinkedHashMap<>();
        try {
            for (PlannedWorkoutStore.PlannedWorkout workout : PlannedWorkoutStore.load(plan)) {
                if (workout != null && workout.date() != null) {
                    map.putIfAbsent(workout.date(), workout);
                }
            }
        } catch (RuntimeException ignored) {
            // 无日程表或表缺失时返回空映射（M2 迁移前兼容）
        }
        return map;
    }

    private static List<ScheduledRow> scheduleRows(String planName, LocalDate from, LocalDate to) {
        List<ScheduledRow> rows = new ArrayList<>();
        try {
            for (PlannedWorkoutStore.ScheduledWorkout workout
                    : PlannedWorkoutStore.loadScheduled(planName)) {
                LocalDate date = workout.date();
                if (date == null || date.isBefore(from) || date.isAfter(to)
                        || !"PLANNED".equals(workout.state())
                        || workout.uuid() == null || workout.uuid().isBlank()) {
                    continue;
                }
                rows.add(new ScheduledRow(workout.uuid(), workout.revision(), date));
            }
        } catch (RuntimeException ignored) {
            // 日程表缺失/迁移前兼容：没有可生成建议的未来日程
        }
        rows.sort(java.util.Comparator.comparing(ScheduledRow::date));
        return rows;
    }

    /** 未来日程最小行。 */
    private record ScheduledRow(String uuid, long revision, LocalDate date) {
    }
}