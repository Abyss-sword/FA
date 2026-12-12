package service;

import model.TrainingRecord;
import model.TrainingSession;

import java.time.LocalDate;
import java.util.Locale;

/**
 * 训练记录筛选：动作关键字 + 日期范围（空值表示不限）。
 */
public final class RecordFilter {

    private RecordFilter() {
    }

    public static boolean matches(TrainingSession session, String keyword,
                                  LocalDate from, LocalDate to) {
        if (session == null) {
            return false;
        }
        if (from != null && session.getDate().isBefore(from)) {
            return false;
        }
        if (to != null && session.getDate().isAfter(to)) {
            return false;
        }
        String normalized = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return true;
        }
        for (TrainingRecord record : session.getRecords()) {
            if (record == null || record.getExercise() == null) {
                continue;
            }
            String raw = record.getExercise().getName();
            String display = util.ExerciseDisplay.name(record.getExercise());
            if ((raw != null && raw.toLowerCase(Locale.ROOT).contains(normalized))
                    || (display != null && display.toLowerCase(Locale.ROOT).contains(normalized))) {
                return true;
            }
        }
        return false;
    }
}
