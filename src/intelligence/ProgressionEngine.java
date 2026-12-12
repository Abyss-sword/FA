package intelligence;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 自适应进阶引擎（ALG-02）：按处方规则与最近可比记录给出可追溯的进阶建议。
 *
 * <p>实现规范 §5.3 伪代码：
 * <ol>
 *   <li>无可比历史 → INSUFFICIENT；</li>
 *   <li>疼痛/失败 → REVIEW_REQUIRED（安全信号优先，覆盖历史充分性）；</li>
 *   <li>所有必需组达到次数上限 + 努力程度达标 + 历史门槛通过 → PROPOSE_INCREASE；</li>
 *   <li>连续低于次数下限且主观努力高 → PROPOSE_REVIEW_OR_DECREASE（只建议复查，不自动减重）；</li>
 *   <li>其余 → HOLD_AND_PROGRESS_REPS。</li>
 * </ol>
 *
 * <p>引擎只接收 kg，显示单位（lb）由 UI 转换，不影响决策；不同器械/追踪类型的历史
 * 会按处方档案（或最近一次记录）过滤，不混用。
 */
public final class ProgressionEngine {

    private final int recentSessionCount;

    public ProgressionEngine() {
        this(AlgorithmVersion.RECENT_SESSIONS_FOR_DECISION);
    }

    public ProgressionEngine(int recentSessionCount) {
        this.recentSessionCount = Math.max(1, recentSessionCount);
    }

    /** 根据处方与历史给出决策；history 可以是混合器械/动作的历史，引擎会自行过滤。 */
    public ProgressionDecision decide(PrescriptionInput prescription, List<ComparableSession> history) {
        if (prescription == null) {
            throw new IllegalArgumentException("处方不能为空");
        }
        List<ComparableSession> valid = validSessions(history);
        if (valid.isEmpty()) {
            return ProgressionDecision.insufficient(
                    List.of(ReasonCodes.MISSING_HISTORY, ReasonCodes.HISTORY_GATE_FAILED), List.of());
        }
        ComparableSession anchor = valid.get(valid.size() - 1);
        TrackingType targetTracking = parseTracking(prescription.trackingType()).orElse(anchor.trackingType());
        String targetEquipment = prescription.equipment() != null ? prescription.equipment() : anchor.equipment();
        List<ComparableSession> comparable = new ArrayList<>();
        for (ComparableSession session : valid) {
            if (session.comparableWith(targetTracking, targetEquipment)) {
                comparable.add(session);
            }
        }
        if (comparable.isEmpty()) {
            return ProgressionDecision.insufficient(
                    List.of(ReasonCodes.INCOMPATIBLE_HISTORY, ReasonCodes.HISTORY_GATE_FAILED), List.of());
        }
        ComparableSession latest = comparable.get(comparable.size() - 1);
        List<String> evidenceRefs = recentSources(comparable);
        if (latest.hasPainOrFailure()) {
            List<String> reasons = new ArrayList<>();
            if (latest.sets().stream().anyMatch(SetOutcome::pain)) {
                reasons.add(ReasonCodes.PAIN_REPORTED);
            }
            if (latest.sets().stream().anyMatch(SetOutcome::failed)) {
                reasons.add(ReasonCodes.FAILED_SET);
            }
            reasons.add(ReasonCodes.REVIEW_LOAD_OR_RECOVERY);
            return new ProgressionDecision(ProgressionDecision.Decision.REVIEW_REQUIRED, null, reasons,
                    ConfidenceClass.LOW, evidenceRefs, AlgorithmVersion.ALG_02);
        }
        if (!latest.trackingType().supportsLoadKg()) {
            return ProgressionDecision.insufficient(
                    List.of(ReasonCodes.UNSUPPORTED_TRACKING_TYPE), evidenceRefs);
        }
        List<String> loadNotes = new ArrayList<>();
        Double currentLoad = prescription.targetLoadKg() != null
                ? prescription.targetLoadKg() : latest.topWorkingWeightKg();
        if (prescription.targetLoadKg() == null && currentLoad != null) {
            loadNotes.add(ReasonCodes.LOAD_DERIVED_FROM_HISTORY);
        }
        double step = prescription.effectiveStepKg();
        if (currentLoad == null) {
            loadNotes.add(ReasonCodes.TARGET_LOAD_MISSING);
        }
        if (step <= 0) {
            loadNotes.add(ReasonCodes.LOAD_STEP_MISSING);
        }
        if (currentLoad == null || step <= 0) {
            return ProgressionDecision.insufficient(loadNotes, evidenceRefs);
        }
        ProgressionDecision decision = switch (prescription.rule()) {
            case MANUAL -> hold(currentLoad, List.of(ReasonCodes.MANUAL_RULE, ReasonCodes.RULE_MANUAL,
                    ReasonCodes.HOLD_AT_CURRENT_LOAD), confidence(comparable, latest, prescription), evidenceRefs);
            case RIR_GUIDED -> evaluateRirGuided(prescription, comparable, latest, currentLoad, step, evidenceRefs);
            case LINEAR -> evaluateDoubleProgression(prescription, comparable, latest, currentLoad, step,
                    evidenceRefs, true);
            case DOUBLE_PROGRESSION -> evaluateDoubleProgression(prescription, comparable, latest, currentLoad,
                    step, evidenceRefs, false);
        };
        return appendReasons(decision, loadNotes);
    }

    private ProgressionDecision evaluateDoubleProgression(PrescriptionInput prescription,
                                                          List<ComparableSession> comparable,
                                                          ComparableSession latest, double currentLoad,
                                                          double step, List<String> evidenceRefs,
                                                          boolean linear) {
        List<String> reasons = new ArrayList<>();
        reasons.add(linear ? ReasonCodes.RULE_LINEAR : ReasonCodes.RULE_DOUBLE_PROGRESSION);
        List<SetOutcome> working = latest.workingSets();
        if (working.size() < prescription.sets()) {
            reasons.add(ReasonCodes.INCOMPLETE_SETS);
            reasons.add(ReasonCodes.HOLD_AT_CURRENT_LOAD);
            return hold(currentLoad, reasons, ConfidenceClass.LOW, evidenceRefs);
        }
        List<SetOutcome> required = working.subList(0, prescription.sets());
        boolean allBelowMin = required.stream().allMatch(set -> set.reps() < prescription.repMin());
        boolean allAtMax = required.stream().allMatch(set -> set.reps() >= prescription.repMax());
        if (allBelowMin) {
            if (isRepeatedBelowMin(comparable, prescription)) {
                reasons.add(ReasonCodes.REPEATED_BELOW_MIN);
                reasons.add(ReasonCodes.HIGH_EFFORT);
                reasons.add(ReasonCodes.REVIEW_LOAD_OR_RECOVERY);
                return new ProgressionDecision(ProgressionDecision.Decision.PROPOSE_REVIEW_OR_DECREASE,
                        null, reasons, ConfidenceClass.LOW, evidenceRefs, AlgorithmVersion.ALG_02);
            }
            reasons.add(ReasonCodes.BELOW_REP_RANGE);
            reasons.add(ReasonCodes.HOLD_AT_CURRENT_LOAD);
            return hold(currentLoad, reasons, ConfidenceClass.LOW, evidenceRefs);
        }
        if (!allAtMax) {
            reasons.add(ReasonCodes.NOT_ALL_SETS_AT_REP_MAX);
            reasons.add(ReasonCodes.HOLD_AT_CURRENT_LOAD);
            return hold(currentLoad, reasons, confidence(comparable, latest, prescription), evidenceRefs);
        }
        reasons.add(ReasonCodes.ALL_SETS_AT_REP_MAX);
        List<Double> rirs = new ArrayList<>();
        for (SetOutcome set : required) {
            if (set.rir() != null) {
                rirs.add(set.rir());
            }
        }
        if (prescription.targetRir() != null) {
            if (rirs.size() < required.size()) {
                if (prescription.requireRir()) {
                    reasons.add(ReasonCodes.RIR_REQUIRED_MISSING);
                    reasons.add(ReasonCodes.EFFORT_GATE_FAILED);
                    reasons.add(ReasonCodes.HOLD_AT_CURRENT_LOAD);
                    return hold(currentLoad, reasons, ConfidenceClass.LOW, evidenceRefs);
                }
                reasons.add(ReasonCodes.REPS_ONLY_MODE);
                return increase(currentLoad, step, reasons, ConfidenceClass.LOW, evidenceRefs);
            }
            if (mean(rirs) + 1e-9 < prescription.targetRir()) {
                reasons.add(ReasonCodes.EFFORT_GATE_FAILED);
                reasons.add(ReasonCodes.HOLD_AT_CURRENT_LOAD);
                return hold(currentLoad, reasons, ConfidenceClass.LOW, evidenceRefs);
            }
            reasons.add(ReasonCodes.EFFORT_GATE_PASSED);
        } else {
            reasons.add(ReasonCodes.REPS_ONLY_MODE);
        }
        reasons.add(ReasonCodes.HISTORY_GATE_PASSED);
        ConfidenceClass confidence = confidence(comparable, latest, prescription);
        if (confidence == ConfidenceClass.INSUFFICIENT) {
            confidence = ConfidenceClass.LOW;
        }
        return increase(currentLoad, step, reasons, confidence, evidenceRefs);
    }

    private ProgressionDecision evaluateRirGuided(PrescriptionInput prescription,
                                                  List<ComparableSession> comparable,
                                                  ComparableSession latest, double currentLoad,
                                                  double step, List<String> evidenceRefs) {
        List<String> reasons = new ArrayList<>();
        reasons.add(ReasonCodes.RULE_RIR_GUIDED);
        if (prescription.targetRir() == null) {
            return ProgressionDecision.insufficient(
                    List.of(ReasonCodes.MISSING_TARGET_RIR), evidenceRefs);
        }
        List<SetOutcome> working = latest.workingSets();
        if (working.size() < prescription.sets()) {
            reasons.add(ReasonCodes.INCOMPLETE_SETS);
            reasons.add(ReasonCodes.HOLD_AT_CURRENT_LOAD);
            return hold(currentLoad, reasons, ConfidenceClass.LOW, evidenceRefs);
        }
        List<SetOutcome> required = working.subList(0, prescription.sets());
        List<Double> rirs = new ArrayList<>();
        for (SetOutcome set : required) {
            if (set.rir() != null) {
                rirs.add(set.rir());
            }
        }
        if (rirs.size() < required.size()) {
            if (prescription.requireRir()) {
                reasons.add(ReasonCodes.RIR_REQUIRED_MISSING);
                reasons.add(ReasonCodes.EFFORT_GATE_FAILED);
                reasons.add(ReasonCodes.HOLD_AT_CURRENT_LOAD);
                return hold(currentLoad, reasons, ConfidenceClass.LOW, evidenceRefs);
            }
            reasons.add(ReasonCodes.REPS_ONLY_MODE);
            boolean allAtMax = required.stream().allMatch(set -> set.reps() >= prescription.repMax());
            if (allAtMax) {
                reasons.add(ReasonCodes.ALL_SETS_AT_REP_MAX);
                reasons.add(ReasonCodes.HISTORY_GATE_PASSED);
                return increase(currentLoad, step, reasons, ConfidenceClass.LOW, evidenceRefs);
            }
            reasons.add(ReasonCodes.HOLD_AT_CURRENT_LOAD);
            return hold(currentLoad, reasons, ConfidenceClass.LOW, evidenceRefs);
        }
        double meanRir = mean(rirs);
        boolean allAtMax = required.stream().allMatch(set -> set.reps() >= prescription.repMax());
        if (allAtMax && meanRir + 1e-9 >= prescription.targetRir() + 1.0) {
            reasons.add(ReasonCodes.ALL_SETS_AT_REP_MAX);
            reasons.add(ReasonCodes.EFFORT_GATE_PASSED);
            reasons.add(ReasonCodes.ABOVE_TARGET_RIR);
            reasons.add(ReasonCodes.HISTORY_GATE_PASSED);
            return increase(currentLoad, step, reasons,
                    confidence(comparable, latest, prescription), evidenceRefs);
        }
        if (meanRir + 1e-9 <= prescription.targetRir() - 1.0) {
            reasons.add(ReasonCodes.BELOW_TARGET_RIR);
            reasons.add(ReasonCodes.REVIEW_LOAD_OR_RECOVERY);
            return new ProgressionDecision(ProgressionDecision.Decision.PROPOSE_REVIEW_OR_DECREASE,
                    null, reasons, ConfidenceClass.LOW, evidenceRefs, AlgorithmVersion.ALG_02);
        }
        reasons.add(ReasonCodes.RIR_WITHIN_TARGET);
        reasons.add(ReasonCodes.HOLD_AT_CURRENT_LOAD);
        return hold(currentLoad, reasons, confidence(comparable, latest, prescription), evidenceRefs);
    }

    /** 建议加重：按器械步长取整，且必须高于当前重量。 */
    private static ProgressionDecision increase(double currentLoad, double step, List<String> reasons,
                                                ConfidenceClass confidence, List<String> evidenceRefs) {
        double suggested = roundToStep(currentLoad + step, step);
        if (suggested <= currentLoad + 1e-9) {
            suggested = roundToStep(currentLoad, step) + step;
        }
        reasons.add(ReasonCodes.INCREASE_ROUNDED_TO_EQUIPMENT_STEP);
        return new ProgressionDecision(ProgressionDecision.Decision.PROPOSE_INCREASE,
                MetricService.round(suggested), reasons, confidence, evidenceRefs, AlgorithmVersion.ALG_02);
    }

    /** 维持当前重量（suggestedLoadKg 回显当前重量，方便 UI 直接展示）。 */
    private static ProgressionDecision hold(double currentLoad, List<String> reasons,
                                            ConfidenceClass confidence, List<String> evidenceRefs) {
        return new ProgressionDecision(ProgressionDecision.Decision.HOLD_AND_PROGRESS_REPS,
                MetricService.round(currentLoad), reasons, confidence, evidenceRefs, AlgorithmVersion.ALG_02);
    }

    /** 连续两次低于次数下限且主观努力高。 */
    private static boolean isRepeatedBelowMin(List<ComparableSession> comparable, PrescriptionInput prescription) {
        if (comparable.size() < 2) {
            return false;
        }
        boolean highEffort = false;
        int checked = 0;
        for (int i = comparable.size() - 1; i >= 0 && checked < 2; i--, checked++) {
            List<SetOutcome> working = comparable.get(i).workingSets();
            if (working.isEmpty()) {
                return false;
            }
            for (SetOutcome set : working) {
                if (set.reps() >= prescription.repMin()) {
                    return false;
                }
                highEffort = highEffort || isHighEffort(set);
            }
        }
        return highEffort;
    }

    private static boolean isHighEffort(SetOutcome set) {
        return (set.rir() != null && set.rir() <= 1.0)
                || (set.rpe() != null && set.rpe() >= 9.0);
    }

    private static ConfidenceClass confidence(List<ComparableSession> comparable,
                                              ComparableSession latest, PrescriptionInput prescription) {
        DataCompleteness completeness = latestCompleteness(latest, prescription);
        ConfidenceClass confidence = ConfidenceClass.fromEvidence(comparable.size(), completeness);
        return confidence == ConfidenceClass.INSUFFICIENT ? ConfidenceClass.LOW : confidence;
    }

    private static DataCompleteness latestCompleteness(ComparableSession latest, PrescriptionInput prescription) {
        if (prescription.targetRir() == null) {
            return DataCompleteness.PARTIAL;
        }
        List<SetOutcome> working = latest.workingSets();
        int considered = Math.min(prescription.sets(), working.size());
        if (considered == 0) {
            return DataCompleteness.INSUFFICIENT;
        }
        for (int i = 0; i < considered; i++) {
            if (working.get(i).rir() == null) {
                return DataCompleteness.PARTIAL;
            }
        }
        return DataCompleteness.FULL;
    }

    private List<ComparableSession> validSessions(List<ComparableSession> history) {
        List<ComparableSession> valid = new ArrayList<>();
        if (history != null) {
            for (ComparableSession session : history) {
                if (session != null && session.sessionCompleted() && session.completedWorkingSetCount() > 0) {
                    valid.add(session);
                }
            }
        }
        valid.sort(Comparator.comparing(ComparableSession::date));
        return valid;
    }

    private List<String> recentSources(List<ComparableSession> comparable) {
        int from = Math.max(0, comparable.size() - recentSessionCount);
        List<String> sources = new ArrayList<>();
        for (ComparableSession session : comparable.subList(from, comparable.size())) {
            sources.add(session.sourceId());
        }
        return sources;
    }

    /** 理由码去重后追加（保持插入顺序）。 */
    private static ProgressionDecision appendReasons(ProgressionDecision decision, List<String> extraReasons) {
        if (extraReasons == null || extraReasons.isEmpty()) {
            return decision;
        }
        Set<String> merged = new LinkedHashSet<>(extraReasons);
        merged.addAll(decision.reasonCodes());
        return new ProgressionDecision(decision.decision(), decision.suggestedLoadKg(), List.copyOf(merged),
                decision.confidenceClass(), decision.evidenceRefs(), decision.algorithmVersion());
    }

    /** 按器械步长取整（四舍五入到步长的整数倍，保留两位小数）。 */
    public static double roundToStep(double value, double step) {
        if (step <= 0) {
            return value;
        }
        return MetricService.round(Math.round(value / step) * step);
    }

    private static double mean(List<Double> values) {
        double sum = 0;
        for (double value : values) {
            sum += value;
        }
        return values.isEmpty() ? 0 : sum / values.size();
    }

    private static Optional<TrackingType> parseTracking(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        for (TrackingType type : TrackingType.values()) {
            if (type.name().equalsIgnoreCase(raw.trim())) {
                return Optional.of(type);
            }
        }
        return Optional.empty();
    }
}
