package application.analysis.core;

import intelligence.DataCompleteness;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 数据集汇总与窗口统计；包内共享，不暴露给 UI。 */
record DatasetStats(AnalysisDataset.Counts counts, LocalDate firstDate, LocalDate lastDate, int historyDays) {

    static DatasetStats of(List<AnalysisDataset.SetInfo> sets, List<AnalysisDataset.SessionInfo> sessions) {
        int effective = 0;
        int warmup = 0;
        int skipped = 0;
        int pending = 0;
        double volume = 0;
        int rpeSamples = 0;
        double rpeSum = 0;
        Set<String> effectiveSessions = new LinkedHashSet<>();
        Set<LocalDate> days = new LinkedHashSet<>();
        Set<String> exercises = new LinkedHashSet<>();
        for (AnalysisDataset.SetInfo set : sets) {
            if (set.warmup()) {
                warmup++;
            } else if (set.effective()) {
                effective++;
                volume += set.volumeKg();
                effectiveSessions.add(set.sessionId());
                days.add(set.date());
                exercises.add(set.exerciseId());
                if (set.effectiveRpe() != null) {
                    rpeSamples++;
                    rpeSum += set.effectiveRpe();
                }
            } else if (TrainingState.SKIPPED.equals(set.state())) {
                skipped++;
            } else {
                pending++;
            }
        }
        LocalDate first = days.stream().min(LocalDate::compareTo).orElse(null);
        LocalDate last = days.stream().max(LocalDate::compareTo).orElse(null);
        int historyDays = first == null || last == null ? 0 : (int) ChronoUnit.DAYS.between(first, last) + 1;
        Double averageRpe = rpeSamples == 0 ? null : rpeSum / rpeSamples;
        AnalysisDataset.Counts counts = new AnalysisDataset.Counts(sets.size(), effective, warmup, skipped,
                pending, effectiveSessions.size(), days.size(), exercises.size(), volume, rpeSamples, averageRpe);
        return new DatasetStats(counts, first, last, historyDays);
    }

    private static final class TrainingState {
        static final String SKIPPED = "SKIPPED";
    }
}
