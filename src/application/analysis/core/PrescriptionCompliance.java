package application.analysis.core;

import intelligence.ComplianceReport;
import intelligence.DataCompleteness;
import intelligence.MetricService;
import intelligence.MetricWindow;
import intelligence.PlannedSchedule;
import intelligence.QualityFlags;
import service.PlannedWorkoutStore;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 3.3-B3 处方达成率：把日程记录转换成只读 {@link PlannedSchedule}，再用
 * {@link MetricService#compliance} 的同一口径计算（完成计划组 / 截止日应完成计划组）。
 *
 * <p>硬性口径：
 * <ul>
 *   <li>跳过 CANCELED 日程；只取日期 ≤ until 的日程；组数取日程动作的处方组数；</li>
 *   <li>0 组动作不计入分母，空日程不产生“必做训练日”；</li>
 *   <li>无日程或应完成组=0 → value=null + INSUFFICIENT + {@link QualityFlags#NO_PLAN}，不按 0；</li>
 *   <li>跳过/未完成的组仍留在分母里，额外组单独统计，不悄悄改分母。</li>
 * </ul>
 */
public final class PrescriptionCompliance {

    /** 指标 id（与 MetricCatalog 契约一致）。 */
    public static final String METRIC_ID = MetricCatalog.PRESCRIPTION_COMPLIANCE.id();

    private PrescriptionCompliance() {
    }

    /**
     * 生成 scope=ALL 的处方达成率观测；dataset 为 null 时返回空列表（完全无数据，不给 0）。
     *
     * @param schedule 日程记录（可为 null/空）；只会读取 date/state/exercises
     * @param until    截止日期（含；null 表示今天）
     */
    public static List<MetricObservation> observations(AnalysisDataset dataset,
                                                       List<PlannedWorkoutStore.ScheduledWorkout> schedule,
                                                       LocalDate until) {
        if (dataset == null) {
            return List.of();
        }
        LocalDate cutoff = until == null ? LocalDate.now() : until;
        PlannedSchedule planned = plannedSchedule(schedule, cutoff);
        ComplianceReport report = new MetricService().compliance(dataset.effectivePlan(), planned, cutoff);
        MetricWindow window = report.complianceRatio() == null ? null : report.complianceRatio().window();
        LocalDate windowStart = window == null ? dataset.firstDate() : window.start();
        LocalDate windowEnd = window == null ? cutoff : window.end();
        Set<String> flags = new TreeSet<>(report.qualityFlags());
        if (report.duePlannedSets() == 0) {
            // 契约：无日程或应完成组=0 都按 N/A（NO_PLAN）处理，不按 0%。
            flags.add(QualityFlags.NO_PLAN);
        }
        Double value = report.complianceRatio() == null ? null : report.complianceRatio().value();
        DataCompleteness completeness;
        if (value == null) {
            completeness = DataCompleteness.INSUFFICIENT;
        } else if (report.completeness() == DataCompleteness.INSUFFICIENT) {
            completeness = DataCompleteness.PARTIAL;
        } else {
            completeness = report.completeness();
        }
        List<String> sourceIds = report.complianceRatio() == null
                ? List.of() : report.complianceRatio().sourceIds();
        MetricObservation observation = new MetricObservation(METRIC_ID,
                MetricCatalog.PRESCRIPTION_COMPLIANCE, value, "ratio", "ALL",
                windowStart, windowEnd, report.duePlannedSets(), report.completedPlannedSets(),
                completeness, List.copyOf(flags), AnalysisRules.RULE_VERSION,
                evidence(sourceIds, dataset));
        return List.of(observation);
    }

    /** 日程记录 → 只读计划快照：跳过 CANCELED、日期晚于截止日、0 组动作与空日程。 */
    static PlannedSchedule plannedSchedule(List<PlannedWorkoutStore.ScheduledWorkout> schedule,
                                           LocalDate until) {
        LocalDate cutoff = until == null ? LocalDate.now() : until;
        List<PlannedSchedule.ScheduledWorkout> workouts = new ArrayList<>();
        if (schedule != null) {
            for (PlannedWorkoutStore.ScheduledWorkout scheduled : schedule) {
                if (scheduled == null || scheduled.date() == null) {
                    continue;
                }
                if (PlannedWorkoutStore.STATE_CANCELED.equalsIgnoreCase(scheduled.state())) {
                    continue;
                }
                if (scheduled.date().isAfter(cutoff)) {
                    continue;
                }
                List<PlannedSchedule.PlannedExercise> exercises = new ArrayList<>();
                for (PlannedWorkoutStore.PlannedExercise exercise : scheduled.exercises()) {
                    if (exercise == null || exercise.sets() <= 0) {
                        continue;
                    }
                    String name = exercise.name() == null ? "" : exercise.name().trim();
                    if (name.isEmpty()) {
                        continue;
                    }
                    exercises.add(new PlannedSchedule.PlannedExercise(name, exercise.sets()));
                }
                if (exercises.isEmpty()) {
                    continue;
                }
                workouts.add(new PlannedSchedule.ScheduledWorkout(scheduled.date(), exercises));
            }
        }
        return new PlannedSchedule(workouts);
    }

    /** 把遵从度来源会话 ID 映射回数据集里的稳定 session ID 与日期；找不到时保留原 ID。 */
    private static List<EvidenceRef> evidence(List<String> sourceIds, AnalysisDataset dataset) {
        List<EvidenceRef> evidence = new ArrayList<>();
        if (sourceIds == null) {
            return List.of();
        }
        for (String sourceId : sourceIds) {
            if (sourceId == null || sourceId.isBlank()) {
                continue;
            }
            AnalysisDataset.SessionInfo session = sessionOf(sourceId, dataset);
            if (session != null) {
                evidence.add(EvidenceRef.session(session.id(), session.date()));
            } else {
                evidence.add(EvidenceRef.session(sourceId, null));
            }
        }
        return List.copyOf(evidence);
    }

    private static AnalysisDataset.SessionInfo sessionOf(String sourceId, AnalysisDataset dataset) {
        for (AnalysisDataset.SessionInfo session : dataset.sessions()) {
            String clientId = session.clientId() == null ? "" : session.clientId().trim();
            String expected = "session:" + (clientId.isEmpty() ? session.date() : clientId);
            if (expected.equals(sourceId)) {
                return session;
            }
        }
        return null;
    }
}
