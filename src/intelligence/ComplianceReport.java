package intelligence;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 计划遵从度（ALG-01）：完成计划组 / 截止目前应完成组；额外组另计，不悄悄改分母。
 *
 * <p>无计划或应完成组数为 0 时返回 N/A（complianceRatio.value()==null + INSUFFICIENT），
 * 并带 NO_PLAN 标记；跳过/改期仍留在分母里。
 */
public record ComplianceReport(Metric complianceRatio, int duePlannedSets, int completedPlannedSets,
                               int extraSets, int dueSessions, int completedSessions,
                               DataCompleteness completeness, Set<String> qualityFlags,
                               List<String> notes) {

    public ComplianceReport {
        duePlannedSets = Math.max(0, duePlannedSets);
        completedPlannedSets = Math.max(0, completedPlannedSets);
        extraSets = Math.max(0, extraSets);
        dueSessions = Math.max(0, dueSessions);
        completedSessions = Math.max(0, completedSessions);
        completeness = completeness == null ? DataCompleteness.INSUFFICIENT : completeness;
        qualityFlags = qualityFlags == null || qualityFlags.isEmpty()
                ? Set.of() : Collections.unmodifiableSet(new TreeSet<>(qualityFlags));
        notes = notes == null ? List.of() : List.copyOf(notes);
    }

    /** 是否有可计算的分母（无计划时为 false → N/A）。 */
    public boolean hasPlan() {
        return duePlannedSets > 0;
    }

    /** 百分数（0–100）；N/A 返回 null，不返回 0。 */
    public Double percent() {
        Double ratio = complianceRatio == null ? null : complianceRatio.value();
        return ratio == null ? null : ratio * 100.0;
    }
}
