package application.adaptive;

import application.analysis.core.AnalysisDataset;
import intelligence.DataCompleteness;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 3.3-RC2 统一结果评价器：自动到期与手动回填走同一套执行证据、窗口、样本、
 * 完整度、混杂因素与基线-干预变化判定。
 *
 * <p>两条硬边界：</p>
 * <ul>
 *   <li>只有“计划已应用”不算执行；必须在观察窗口找到目标动作的实际有效训练组，
 *       否则 NOT_EXECUTED，不能评价为 MET。</li>
 *   <li>结果改善按“相对基线的干预方向变化”判定，不把“目标已经达成”当作干预有效；
 *       目标达成状态单独返回。</li>
 * </ul>
 */
public final class OutcomeEvaluator {

    public static final String GOAL_ACHIEVED = "ACHIEVED";
    public static final String GOAL_IN_PROGRESS = "IN_PROGRESS";
    public static final String GOAL_UNKNOWN = "UNKNOWN";

    private OutcomeEvaluator() {
    }

    /** RC4 执行证据：稳定日程关联 + 冻结处方 + 真实时间 + 负荷/处方两层结果。 */
    public record Execution(String state, boolean actualTraining, int effectiveSets,
                            String detail, List<String> evidenceRefs, String sessionId,
                            String sessionTitle, LocalDate executedDate, Double targetWeightKg,
                            Double actualWeightKg, int plannedSets, String proposalId,
                            String workoutUuid, String reasonCode, boolean loadExecuted,
                            boolean prescriptionAchieved, int repsMin, int repsMax,
                            int repsInRange, String executedAt) {
        /** 兼容 RC2 五参构造。 */
        public Execution(String state, boolean actualTraining, int effectiveSets,
                         String detail, List<String> evidenceRefs) {
            this(state, actualTraining, effectiveSets, detail, evidenceRefs, "", "", null,
                    null, null, 0, "", "", "", false, false, 0, 0, 0, "");
        }

        public Execution {
            state = state == null ? OutcomePlan.EXECUTION_NOT_EXECUTED : state;
            detail = detail == null ? "" : detail;
            evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
            sessionId = sessionId == null ? "" : sessionId;
            sessionTitle = sessionTitle == null ? "" : sessionTitle;
            proposalId = proposalId == null ? "" : proposalId;
            workoutUuid = workoutUuid == null ? "" : workoutUuid;
            reasonCode = reasonCode == null ? "" : reasonCode;
            executedAt = executedAt == null ? "" : executedAt;
            repsMin = Math.max(0, repsMin);
            repsMax = Math.max(repsMin, repsMax);
        }

        public boolean completeExecution() {
            return OutcomePlan.EXECUTION_EXECUTED.equals(state)
                    || OutcomePlan.EXECUTION_DELAYED.equals(state);
        }
    }

    /** 观测证据：可以是自动指标，也可以是用户手动回填；完整度/样本数由同一门槛判断。 */
    public record Observation(Double value, String unit, int sampleCount, String completeness,
                              String datasetVersion, List<String> evidenceRefs, String source,
                              String observedAt) {
        /** 兼容 RC2 六参构造。 */
        public Observation(Double value, String unit, int sampleCount, String completeness,
                           String datasetVersion, List<String> evidenceRefs) {
            this(value, unit, sampleCount, completeness, datasetVersion, evidenceRefs,
                    "AUTOMATIC", null);
        }

        public Observation {
            unit = unit == null ? "" : unit;
            completeness = completeness == null ? DataCompleteness.INSUFFICIENT.name() : completeness;
            datasetVersion = datasetVersion == null ? "" : datasetVersion;
            evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
            source = source == null || source.isBlank() ? "AUTOMATIC" : source;
            observedAt = observedAt == null ? null : observedAt;
        }
    }

    public record Result(String status, Double observedValue, String observedAt, String completeness,
                         String conclusion, List<String> limitations, String datasetVersion,
                         List<String> evidenceRefs, Double interventionDelta, String goalAchievement,
                         String executionState, Double executionValue, String executedAt) {
        public Result(String status, Double observedValue, String observedAt, String completeness,
                      String conclusion, List<String> limitations, String datasetVersion,
                      List<String> evidenceRefs, Double interventionDelta, String goalAchievement) {
            this(status, observedValue, observedAt, completeness, conclusion, limitations,
                    datasetVersion, evidenceRefs, interventionDelta, goalAchievement, "", null, null);
        }
    }

    /**
     * RC4 严格执行核验：只认冻结快照中同一 sourceWorkoutUuid 的会话；
     * 缺稳定关联/缺真实时间戳的历史记录只能是 UNVERIFIED，不按同一天同名动作猜测。
     */
    public static Execution execution(String proposalState, AnalysisDataset dataset,
                                      OutcomePlan plan, ProposalExecutionTarget.Target target) {
        String state = proposalState == null ? "" : proposalState.trim().toUpperCase(Locale.ROOT);
        if (!"APPLIED".equals(state)) {
            String detail = state.isBlank() ? "没有提案记录"
                    : switch (state) {
                        case "AWAITING_CONFIRMATION" -> "提案仍在等待确认，未执行";
                        case "REJECTED" -> "提案已被拒绝";
                        case "CONFLICT" -> "提案应用时日程冲突，未执行";
                        default -> "提案当前状态 " + state + "，未确认执行";
                    };
            String planState = switch (state) {
                case "REJECTED" -> OutcomePlan.EXECUTION_REJECTED;
                case "CONFLICT" -> OutcomePlan.EXECUTION_CONFLICT;
                default -> OutcomePlan.EXECUTION_NOT_EXECUTED;
            };
            return new Execution(planState, false, 0, detail, List.of(), "", "", null,
                    null, null, 0, "", "", state, false, false, 0, 0, 0, "");
        }
        if (target == null || !target.complete()) {
            return new Execution(OutcomePlan.EXECUTION_UNVERIFIED, false, 0,
                    "提案已应用但缺少冻结处方快照，无法确认实际执行", List.of(),
                    "", "", null, target == null ? null : target.targetWeightKg(), null,
                    target == null ? 0 : target.plannedSets(),
                    target == null ? "" : target.proposalId(),
                    target == null ? "" : target.workoutUuid(), "TARGET_UNVERIFIED",
                    false, false, 0, 0, 0, "");
        }
        if (dataset == null) {
            return new Execution(OutcomePlan.EXECUTION_UNVERIFIED, false, 0,
                    "缺少训练数据集，无法核验执行", List.of(), "", "", null,
                    target.targetWeightKg(), null, target.plannedSets(),
                    target.proposalId(), target.workoutUuid(), "DATASET_MISSING",
                    false, false, target.repsMin(), target.repsMax(), 0, "");
        }

        Map<String, String> stableByExerciseId = new LinkedHashMap<>();
        for (AnalysisDataset.ExerciseInfo exercise : dataset.exercises()) {
            // 只把真实动作库 catalog ID 当作稳定 ID；分析键 exercise:<name> 不是库 ID。
            stableByExerciseId.put(exercise.id(), exercise.catalogExerciseId());
        }
        LocalDate appliedDate = target.appliedAt().atZone(
                java.time.ZoneId.systemDefault()).toLocalDate();
        AnalysisDataset.SessionInfo targetSession = null;
        AnalysisDataset.SessionInfo otherSession = null;
        AnalysisDataset.SessionInfo legacySession = null;
        AnalysisDataset.SessionInfo cancelledSession = null;
        List<AnalysisDataset.SetInfo> targetSets = new ArrayList<>();
        List<AnalysisDataset.SetInfo> otherSets = new ArrayList<>();
        boolean revisionMismatch = false;
        boolean revisionMissing = false;
        boolean timestampMissing = false;
        Instant earliest = null;

        for (AnalysisDataset.SessionInfo session : dataset.sessions()) {
            if (session.date().isBefore(appliedDate)) continue;
            List<AnalysisDataset.SetInfo> sets = new ArrayList<>();
            for (AnalysisDataset.SetInfo set : dataset.sets()) {
                if (!set.effective() || !session.id().equals(set.sessionId())) continue;
                String actualStable = stableByExerciseId.getOrDefault(set.exerciseId(), "");
                boolean nameMatch = set.exerciseName().equalsIgnoreCase(target.exerciseName());
                boolean identityMatch = target.exerciseId().isBlank()
                        ? nameMatch
                        : (target.exerciseId().equals(actualStable)
                        || (actualStable.isBlank() && nameMatch));
                if (!identityMatch) continue;
                Instant at = executionInstant(set, session);
                if (at == null) {
                    timestampMissing = true;
                    continue;
                }
                if (at.isBefore(target.appliedAt())) continue;
                sets.add(set);
            }
            if (sets.isEmpty()) {
                if ((AnalysisDataset.SessionInfo) session != null
                        && isCancelled(session)
                        && target.workoutUuid().equals(session.sourceWorkoutUuid())) {
                    cancelledSession = session;
                }
                continue;
            }
            boolean linked = !session.sourceWorkoutUuid().isBlank()
                    && target.workoutUuid().equals(session.sourceWorkoutUuid());
            if (linked && isCancelled(session) && targetSets.isEmpty()) {
                cancelledSession = session;
            } else if (linked) {
                // P0：同 UUID 但任一侧 revision 缺失，不能证明是同一处方版本 → UNVERIFIED。
                if (session.sourcePrescriptionRevision() <= 0 || target.appliedRevision() <= 0) {
                    revisionMissing = true;
                    continue;
                }
                if (session.sourcePrescriptionRevision() != target.appliedRevision()) {
                    revisionMismatch = true;
                    continue;
                }
                if (targetSession == null) targetSession = session;
                targetSets.addAll(sets);
                for (AnalysisDataset.SetInfo set : sets) {
                    Instant at = executionInstant(set, session);
                    if (at != null && (earliest == null || at.isBefore(earliest))) earliest = at;
                }
            } else if (session.sourceWorkoutUuid().isBlank()) {
                if (legacySession == null) legacySession = session;
            } else if (otherSession == null) {
                otherSession = session;
                otherSets.addAll(sets);
            }
        }

        if (targetSets.isEmpty()) {
            if (!target.workoutExists()) {
                return new Execution(OutcomePlan.EXECUTION_CANCELLED, false, 0,
                        "目标日程已被删除/取消，不伪造执行",
                        List.of("cancel:" + target.workoutUuid()), "", "", target.scheduledDate(),
                        target.targetWeightKg(), null, target.plannedSets(), target.proposalId(),
                        target.workoutUuid(), "SCHEDULE_DELETED", false, false,
                        target.repsMin(), target.repsMax(), 0, "");
            }
            if (cancelledSession != null) {
                return new Execution(OutcomePlan.EXECUTION_CANCELLED, false, 0,
                        "目标日程已被取消，不伪造执行", List.of("cancel:" + target.workoutUuid()),
                        cancelledSession.id(), cancelledSession.title(), cancelledSession.date(),
                        target.targetWeightKg(), null, target.plannedSets(), target.proposalId(),
                        target.workoutUuid(), "CANCELLED", false, false, target.repsMin(),
                        target.repsMax(), 0, "");
            }
            if (otherSession != null) {
                return new Execution(OutcomePlan.EXECUTION_DEVIATED, true, otherSets.size(),
                        "目标动作训练属于其他日程（sourceWorkoutUuid 不一致），不算本次干预执行",
                        ids(otherSets, otherSession), otherSession.id(), otherSession.title(),
                        otherSession.date(), target.targetWeightKg(), maxWeight(otherSets),
                        target.plannedSets(), target.proposalId(), target.workoutUuid(),
                        "OTHER_SCHEDULE", false, false, target.repsMin(), target.repsMax(), 0, "");
            }
            boolean unverifiedEvidence = timestampMissing || legacySession != null
                    || revisionMismatch || revisionMissing;
            String reason = timestampMissing ? "TIMESTAMP_MISSING"
                    : (legacySession != null ? "LEGACY_SESSION_UNVERIFIED"
                    : (revisionMissing ? "REVISION_MISSING"
                    : (revisionMismatch ? "REVISION_MISMATCH" : "NO_LINKED_SESSION")));
            String detail;
            if (timestampMissing) {
                detail = "有目标动作训练但缺少真实完成时间戳，无法证明是应用后执行";
            } else if (legacySession != null) {
                detail = "历史训练会话缺少 sourceWorkoutUuid，不能按同一天同名动作猜测执行";
            } else if (revisionMissing) {
                detail = "训练会话或目标缺少处方 revision，不能证明同一版本";
            } else if (revisionMismatch) {
                detail = "训练会话来自其他处方 revision，不能归因本次干预";
            } else {
                detail = "提案应用后没有该稳定日程的实际训练，不能只凭计划修改评价";
            }
            return new Execution(unverifiedEvidence ? OutcomePlan.EXECUTION_UNVERIFIED
                            : OutcomePlan.EXECUTION_PLANNED_ONLY,
                    false, 0, detail,
                    List.of("planned:" + target.workoutUuid()), "", "", null,
                    target.targetWeightKg(), null, target.plannedSets(), target.proposalId(),
                    target.workoutUuid(), reason, false, false, target.repsMin(),
                    target.repsMax(), 0, "");
        }

        int targetWeightSets = 0;
        int deviatedSets = 0;
        int repsInRange = 0;
        for (AnalysisDataset.SetInfo set : targetSets) {
            boolean weightMatch = Math.abs(set.weightKg() - target.targetWeightKg()) <= 0.001;
            if (weightMatch) targetWeightSets++; else deviatedSets++;
            if (target.repsMin() > 0 && target.repsMax() > 0
                    && set.reps() >= target.repsMin() && set.reps() <= target.repsMax()) {
                repsInRange++;
            }
        }
        boolean loadExecuted = targetWeightSets >= target.plannedSets() && deviatedSets == 0;
        boolean prescriptionAchieved = loadExecuted
                && repsInRange >= target.plannedSets()
                && targetSets.size() >= target.plannedSets();
        boolean delayed = target.scheduledDate() != null && targetSession != null
                && targetSession.date().isAfter(target.scheduledDate());
        String executionState;
        String reason;
        if (targetWeightSets == 0) {
            executionState = OutcomePlan.EXECUTION_DEVIATED;
            reason = "WEIGHT_DEVIATED";
        } else if (!prescriptionAchieved) {
            executionState = OutcomePlan.EXECUTION_PARTIALLY_EXECUTED;
            reason = !loadExecuted ? (deviatedSets > 0 ? "PARTIAL_WEIGHT_MATCH" : "PARTIAL_SETS")
                    : "REPS_BELOW_TARGET";
        } else if (delayed) {
            executionState = OutcomePlan.EXECUTION_DELAYED;
            reason = "DELAYED_EXECUTION";
        } else {
            executionState = OutcomePlan.EXECUTION_EXECUTED;
            reason = "PRESCRIPTION_MATCH";
        }
        String executedAt = earliest == null ? "" : earliest.toString();
        LocalDate executedDate = earliest == null ? targetSession.date()
                : earliest.atZone(java.time.ZoneId.systemDefault()).toLocalDate();
        String detail = "目标日程训练 " + targetSets.size() + " 组，建议重量 " + targetWeightSets
                + " 组、偏离 " + deviatedSets + " 组；达到次数区间 " + repsInRange
                + " 组（计划 " + target.plannedSets() + " 组 " + target.repsMin() + "-"
                + target.repsMax() + " 次）；负荷干预=" + (loadExecuted ? "已执行" : "未完成")
                + "，完整处方=" + (prescriptionAchieved ? "已达成" : "未达成");
        return new Execution(executionState, true, targetSets.size(), detail,
                ids(targetSets, targetSession), targetSession.id(), targetSession.title(),
                executedDate, target.targetWeightKg(), maxWeight(targetSets),
                target.plannedSets(), target.proposalId(), target.workoutUuid(), reason,
                loadExecuted, prescriptionAchieved, target.repsMin(), target.repsMax(),
                repsInRange, executedAt);
    }

    private static boolean isCancelled(AnalysisDataset.SessionInfo session) {
        return "ABANDONED".equalsIgnoreCase(session.status())
                || "CANCELLED".equalsIgnoreCase(session.status());
    }

    private static Instant executionInstant(AnalysisDataset.SetInfo set,
                                             AnalysisDataset.SessionInfo session) {
        for (String value : new String[] {set.completedAt(), session.endedAt(), session.startedAt()}) {
            if (value == null || value.isBlank()) continue;
            try {
                return Instant.parse(value.trim());
            } catch (RuntimeException ignored) {
            }
        }
        // RC4：绝不把日期当天零点当“真实执行时间”。
        return null;
    }

    private static List<String> ids(List<AnalysisDataset.SetInfo> sets,
                                    AnalysisDataset.SessionInfo session) {
        List<String> refs = new ArrayList<>();
        for (AnalysisDataset.SetInfo set : sets) {
            if (refs.size() < 20) refs.add(set.id());
        }
        if (session != null) refs.add(session.id());
        return refs;
    }

    private static Double maxWeight(List<AnalysisDataset.SetInfo> sets) {
        return sets.stream().mapToDouble(AnalysisDataset.SetInfo::weightKg).max().stream()
                .boxed().findFirst().orElse(null);
    }

    /** 统一评价；自动到期与手动回填都调用本方法。 */
    public static Result evaluate(OutcomePlan plan, String direction,
                                  Observation observation, Execution execution,
                                  List<String> confounders, LocalDate today) {
        return evaluate(plan, "", direction, observation, execution, confounders, today);
    }

    public static Result evaluate(OutcomePlan plan, String metricId, String direction,
                                  Observation observation, Execution execution,
                                  List<String> confounders, LocalDate today) {
        LocalDate date = today == null ? LocalDate.now() : today;
        OutcomePlan snapshot = plan == null ? OutcomePlan.empty() : plan;
        List<String> limitations = new ArrayList<>();
        if (!snapshot.windowEnded(date.toString())) {
            return result(OutcomeEvaluation.WAITING, observation, null, limitations,
                    evaluationTime(snapshot), null, GOAL_UNKNOWN,
                    "观察窗口尚未结束，不能给出干预结论");
        }
        if (execution != null && (OutcomePlan.EXECUTION_DEVIATED.equals(execution.state())
                || OutcomePlan.EXECUTION_UNVERIFIED.equals(execution.state())
                || OutcomePlan.EXECUTION_CANCELLED.equals(execution.state())
                || OutcomePlan.EXECUTION_REJECTED.equals(execution.state())
                || OutcomePlan.EXECUTION_CONFLICT.equals(execution.state()))) {
            limitations.add(execution.state());
            limitations.add(execution.reasonCode());
            return result(OutcomeEvaluation.NOT_EXECUTED, null, execution.state(), limitations,
                    evaluationTime(snapshot), null, GOAL_UNKNOWN, execution.detail());
        }
        if (execution == null || !execution.actualTraining()) {
            limitations.add("NO_ACTUAL_TRAINING");
            if (execution != null && !execution.detail().isBlank()) {
                limitations.add(execution.state());
            }
            return result(OutcomeEvaluation.NOT_EXECUTED, null, execution == null
                            ? null : execution.state(), limitations, evaluationTime(snapshot),
                    null, GOAL_UNKNOWN,
                    execution == null || execution.detail().isBlank()
                            ? "没有实际训练执行证据，不能评价干预效果" : execution.detail());
        }
        if (confounders != null && !confounders.isEmpty()) {
            limitations.addAll(confounders);
            limitations.add("CONFOUNDERS_PRESENT");
            limitations.add("CONFOUNDED");
            return result(OutcomeEvaluation.CONFOUNDED, observation, execution.state(), limitations,
                    evaluationTime(snapshot), null,
                    goalAchievement(snapshot, direction, observation == null ? null : observation.value()),
                    "存在混杂因素，不能把变化归因为本次干预");
        }
        if (observation == null || observation.value() == null
                || observation.sampleCount() < minimumSamples(metricId, snapshot)) {
            limitations.add("INSUFFICIENT_SAMPLE");
            return result(OutcomeEvaluation.INSUFFICIENT, observation, execution.state(), limitations,
                    evaluationTime(snapshot), null,
                    GOAL_UNKNOWN, "有效样本不足，不能判断干预是否改善");
        }
        if (DataCompleteness.INSUFFICIENT.name().equalsIgnoreCase(observation.completeness())) {
            limitations.add("DATA_INSUFFICIENT");
            return result(OutcomeEvaluation.INSUFFICIENT, observation, execution.state(), limitations,
                    evaluationTime(snapshot), null,
                    GOAL_UNKNOWN, "数据完整度为 INSUFFICIENT，不能标记达成");
        }
        if (!DataCompleteness.FULL.name().equalsIgnoreCase(observation.completeness())) {
            limitations.add("DATA_PARTIAL");
        }
        if (OutcomePlan.EXECUTION_PARTIALLY_EXECUTED.equals(execution.state())) {
            limitations.add("PARTIAL_EXECUTION");
        }
        if (OutcomePlan.EXECUTION_DELAYED.equals(execution.state())) {
            limitations.add("DELAYED_EXECUTION");
        }
        if (!execution.loadExecuted()) limitations.add("LOAD_INTERVENTION_NOT_EXECUTED");
        if (!execution.prescriptionAchieved()) limitations.add("PRESCRIPTION_NOT_ACHIEVED");
        String goalState = goalAchievement(snapshot, direction, observation.value());
        double baseline = snapshot.baselineValue() == null ? Double.NaN : snapshot.baselineValue();
        if (!Double.isFinite(baseline)) {
            limitations.add("BASELINE_MISSING");
            return result(OutcomeEvaluation.INSUFFICIENT, observation, execution.state(), limitations,
                    evaluationTime(snapshot), null, goalState, "没有基线，不能评价相对改善");
        }
        String dir = direction == null ? "" : direction.trim().toUpperCase(Locale.ROOT);
        double rawDelta = observation.value() - baseline;
        Double interventionDelta = switch (dir) {
            case "UP" -> rawDelta;
            case "DOWN" -> -rawDelta;
            case "MAINTAIN", "HOLD" -> withinMaintain(snapshot, observation.value()) ? 0.0 : rawDelta;
            default -> null;
        };
        if (interventionDelta == null) {
            limitations.add("DIRECTION_UNKNOWN");
            return result(OutcomeEvaluation.INSUFFICIENT, observation, execution.state(), limitations,
                    evaluationTime(snapshot), null, goalState, "方向未知，不能评价干预改善");
        }
        double minChange = minChange(snapshot);
        String status;
        String label;
        if ("MAINTAIN".equals(dir) || "HOLD".equals(dir)) {
            if (withinMaintain(snapshot, observation.value())) {
                status = OutcomeEvaluation.MET;
                label = "维持带内";
            } else if (Math.abs(interventionDelta) <= minChange) {
                status = OutcomeEvaluation.PARTIALLY_MET;
                label = "轻微偏离维持带";
            } else {
                status = OutcomeEvaluation.NOT_MET;
                label = "偏离维持带";
            }
        } else if (interventionDelta >= minChange) {
            status = OutcomeEvaluation.MET;
            label = "达到最小有意义改善";
        } else if (interventionDelta > 0) {
            status = OutcomeEvaluation.PARTIALLY_MET;
            label = "有改善但低于最小有意义变化";
        } else {
            status = OutcomeEvaluation.NOT_MET;
            label = "未改善或方向相反";
        }
        String conclusion = "本次干预：" + signed(interventionDelta) + "（基线 " + round(baseline)
                + "，最小有意义变化 " + round(minChange) + "），" + label + "；目标状态："
                + goalState + (snapshot.expectedTargetValue() == null ? ""
                : "（目标 " + round(snapshot.expectedTargetValue()) + "）");
        limitations.add("CAUSAL_ATTRIBUTION_REQUIRES_CONFOUNDER_CHECK");
        return result(status, observation, execution.state(), limitations,
                evaluationTime(snapshot), interventionDelta, goalState, conclusion);
    }

    private static Result result(String status, Observation observation, String executionState,
                                 List<String> limitations, String at, Double delta,
                                 String goalState, String conclusion) {
        List<String> all = new ArrayList<>(limitations == null ? List.of() : limitations);
        if (executionState != null && all.stream().noneMatch(executionState::equals)) {
            all.add(executionState);
        }
        return new Result(status, observation == null ? null : observation.value(), at,
                observation == null ? DataCompleteness.INSUFFICIENT.name() : observation.completeness(),
                conclusion, List.copyOf(all), observation == null ? "" : observation.datasetVersion(),
                observation == null ? List.of() : observation.evidenceRefs(), delta,
                goalState == null ? GOAL_UNKNOWN : goalState);
    }

    private static String evaluationTime(OutcomePlan snapshot) {
        return snapshot.evaluatedAt() == null ? java.time.Instant.now().toString() : snapshot.evaluatedAt();
    }

    private static int minimumSamples(String metricId, OutcomePlan plan) {
        int required = application.analysis.core.GoalMetricCatalog.minimumSamples(metricId);
        return Math.max(1, required);
    }

    private static boolean withinMaintain(OutcomePlan plan, double value) {
        if (plan == null) return false;
        Double low = plan.expectedRangeLow();
        Double high = plan.expectedRangeHigh();
        return low != null && high != null && value >= low - 1e-9 && value <= high + 1e-9;
    }

    private static double minChange(OutcomePlan plan) {
        if (plan != null && plan.minMeaningfulChange() != null && plan.minMeaningfulChange() > 0) {
            return plan.minMeaningfulChange();
        }
        double baseline = plan == null || plan.baselineValue() == null ? 0 : plan.baselineValue();
        return Math.max(0.01, Math.abs(baseline) * 0.01);
    }

    private static String goalAchievement(OutcomePlan plan, String direction, Double observed) {
        if (plan == null || observed == null) return GOAL_UNKNOWN;
        String dir = direction == null ? "" : direction.trim().toUpperCase(Locale.ROOT);
        if ("MAINTAIN".equals(dir) || "HOLD".equals(dir)) {
            Double low = plan.expectedRangeLow();
            Double high = plan.expectedRangeHigh();
            if (low == null || high == null) return GOAL_UNKNOWN;
            return observed >= low - 1e-9 && observed <= high + 1e-9 ? GOAL_ACHIEVED : GOAL_IN_PROGRESS;
        }
        if (plan.expectedTargetValue() == null) return GOAL_UNKNOWN;
        if ("DOWN".equals(dir)) {
            return observed <= plan.expectedTargetValue() + 1e-9 ? GOAL_ACHIEVED : GOAL_IN_PROGRESS;
        }
        return observed >= plan.expectedTargetValue() - 1e-9 ? GOAL_ACHIEVED : GOAL_IN_PROGRESS;
    }

    private static LocalDate date(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static String signed(double value) {
        return (value >= 0 ? "+" : "") + round(value);
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
