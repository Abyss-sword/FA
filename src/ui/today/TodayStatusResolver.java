package ui.today;

import model.TrainingPlan;
import model.TrainingSession;
import service.PlannedWorkoutStore;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * 「今日」页状态解析（纯逻辑，不依赖 JavaFX，可单测）。
 *
 * <p>负责 M1-08 的可验证规则：主行动唯一（继续草稿 > 今日计划 > 自由训练 > 建立计划）、
 * 本周完成度、距上次训练天数，以及 1–3 条可解释建议；数据不足时显式标记，不伪造结论。
 */
public final class TodayStatusResolver {

    /** 首屏唯一主行动。 */
    public enum PrimaryAction {
        CONTINUE_DRAFT, START_PLANNED, START_FREE, CREATE_PLAN
    }

    /** 建议类型；文案与解释由 UI 按 key 渲染。 */
    public enum SuggestionKind {
        TODAY_PLANNED, WEEK_NOT_STARTED, NEED_MORE_DATA, LONG_BREAK, WEEK_GOAL_MET
    }

    /** 一条建议；value 的语义随 kind 变化（组数/天数/次数），insufficientData 表示样本不足。 */
    public record Suggestion(SuggestionKind kind, int value, boolean insufficientData) {
    }

    /** 首页状态快照。 */
    public record Status(PrimaryAction primaryAction,
                         boolean hasDraft, int draftSetCount,
                         boolean plannedToday, int plannedSetsToday, String plannedFocus,
                         int weekTrained, int weekPlanned, double weekProgress,
                         int totalSessions, Integer daysSinceLastTraining,
                         List<Suggestion> suggestions) {
    }

    private TodayStatusResolver() {
    }

    /**
     * 解析首页状态。
     *
     * @param plan       当前训练计划（可能为空计划）
     * @param today      当前日期
     * @param hasDraft   是否存在可恢复的现场训练草稿
     * @param draftSetCount 草稿中的确认组数（仅展示用）
     * @param schedule   训练日程（由调用方从 PlannedWorkoutStore 读取后传入，便于测试）
     */
    public static Status resolve(TrainingPlan plan, LocalDate today, boolean hasDraft, int draftSetCount,
                                 List<PlannedWorkoutStore.PlannedWorkout> schedule) {
        List<PlannedWorkoutStore.PlannedWorkout> safeSchedule = schedule == null ? List.of() : schedule;
        PlannedWorkoutStore.PlannedWorkout planned = null;
        for (PlannedWorkoutStore.PlannedWorkout workout : safeSchedule) {
            if (workout != null && today.equals(workout.date())) {
                planned = workout;
                break;
            }
        }
        int plannedSetsToday = 0;
        if (planned != null) {
            for (PlannedWorkoutStore.PlannedExercise exercise : planned.exercises()) {
                plannedSetsToday += Math.max(0, exercise.sets());
            }
        }

        LocalDate monday = today.with(DayOfWeek.MONDAY);
        LocalDate sunday = monday.plusDays(6);
        int weekTrained = 0;
        int totalSessions = 0;
        LocalDate latestDate = null;
        for (TrainingSession session : plan.getSessions()) {
            if (session == null || session.isEmpty()) {
                continue;
            }
            totalSessions++;
            if (!session.getDate().isAfter(sunday) && !session.getDate().isBefore(monday)) {
                weekTrained++;
            }
            if (latestDate == null || session.getDate().isAfter(latestDate)) {
                latestDate = session.getDate();
            }
        }
        int weekPlanned = 0;
        for (PlannedWorkoutStore.PlannedWorkout workout : safeSchedule) {
            if (workout != null && !workout.date().isBefore(monday) && !workout.date().isAfter(sunday)) {
                weekPlanned++;
            }
        }
        double weekProgress = weekPlanned == 0 ? 0 : Math.min(1.0, weekTrained / (double) weekPlanned);
        Integer daysSince = latestDate == null ? null
                : (int) Math.max(0, ChronoUnit.DAYS.between(latestDate, today));

        PrimaryAction action;
        if (hasDraft) {
            action = PrimaryAction.CONTINUE_DRAFT;
        } else if (planned != null) {
            action = PrimaryAction.START_PLANNED;
        } else if (totalSessions == 0) {
            action = PrimaryAction.CREATE_PLAN;
        } else {
            action = PrimaryAction.START_FREE;
        }

        List<Suggestion> suggestions = new ArrayList<>();
        if (planned != null) {
            suggestions.add(new Suggestion(SuggestionKind.TODAY_PLANNED, plannedSetsToday, false));
        } else if (weekPlanned > 0 && weekTrained == 0) {
            suggestions.add(new Suggestion(SuggestionKind.WEEK_NOT_STARTED, weekPlanned, false));
        }
        if (totalSessions < 3) {
            suggestions.add(new Suggestion(SuggestionKind.NEED_MORE_DATA, totalSessions, true));
        } else if (daysSince != null && daysSince >= 7) {
            suggestions.add(new Suggestion(SuggestionKind.LONG_BREAK, daysSince, false));
        }
        if (weekPlanned > 0 && weekTrained >= weekPlanned) {
            suggestions.add(new Suggestion(SuggestionKind.WEEK_GOAL_MET, weekTrained, false));
        }
        if (suggestions.size() > 3) {
            suggestions = new ArrayList<>(suggestions.subList(0, 3));
        }

        String focus = planned == null || planned.focus() == null ? "" : planned.focus();
        return new Status(action, hasDraft, draftSetCount, planned != null, plannedSetsToday, focus,
                weekTrained, weekPlanned, weekProgress, totalSessions, daysSince, List.copyOf(suggestions));
    }
}