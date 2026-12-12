package service;

import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 肌肉群恢复热力图：按最近训练日期估算各肌群恢复进度。
 *
 * <p>恢复时长（粗略）：腿部 / 背部 72 小时，其余 48 小时。
 */
public final class MuscleRecoveryEstimator {

    public record MuscleStatus(MuscleGroup group, LocalDate lastTrained,
                               double hoursSince, double recoveryHours) {

        public boolean recovered() {
            return lastTrained == null || hoursSince >= recoveryHours;
        }

        public double progress() {
            return lastTrained == null ? 1.0 : Math.min(1.0, hoursSince / recoveryHours);
        }

        public String levelKey() {
            if (lastTrained == null) {
                return "recovery.none";
            }
            if (recovered()) {
                return "recovery.recovered";
            }
            return progress() < 0.5 ? "recovery.recent" : "recovery.recovering";
        }
    }

    private MuscleRecoveryEstimator() {
    }

    public static double recoveryHours(MuscleGroup group) {
        return group == MuscleGroup.LEGS || group == MuscleGroup.BACK ? 72.0 : 48.0;
    }

    public static List<MuscleStatus> status(TrainingPlan plan, LocalDateTime now) {
        Map<MuscleGroup, LocalDate> lastTrained = new EnumMap<>(MuscleGroup.class);
        if (plan != null) {
            for (TrainingSession session : plan.getSessions()) {
                if (session == null || session.isEmpty()) {
                    continue;
                }
                for (TrainingRecord record : session.getRecords()) {
                    if (record == null || record.getExercise() == null) {
                        continue;
                    }
                    MuscleGroup group = record.getExercise().getMuscleGroup();
                    LocalDate old = lastTrained.get(group);
                    if (old == null || session.getDate().isAfter(old)) {
                        lastTrained.put(group, session.getDate());
                    }
                }
            }
        }
        List<MuscleStatus> statuses = new ArrayList<>();
        for (MuscleGroup group : MuscleGroup.values()) {
            LocalDate last = lastTrained.get(group);
            double hours = last == null ? 0 : Duration.between(
                    last.atStartOfDay(), now).toMinutes() / 60.0;
            statuses.add(new MuscleStatus(group, last, Math.max(0, hours), recoveryHours(group)));
        }
        return statuses;
    }
}
