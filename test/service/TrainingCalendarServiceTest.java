package service;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrainingCalendarServiceTest {

    private TrainingPlan planWithSessions(LocalDate... dates) {
        TrainingPlan plan = new TrainingPlan("日历测试");
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        for (LocalDate date : dates) {
            TrainingSession session = new TrainingSession(date);
            session.addRecord(new TrainingRecord(squat, List.of(new TrainingSet(100, 10)), 8, 90));
            plan.addSession(session);
        }
        return plan;
    }

    @Test
    void monthStatsAggregatesSessionsAndVolume() {
        LocalDate first = LocalDate.of(2026, 3, 2);
        LocalDate second = LocalDate.of(2026, 3, 5);
        TrainingPlan plan = planWithSessions(first, first, second);

        List<TrainingCalendarService.DayStat> stats =
                TrainingCalendarService.monthStats(plan, YearMonth.of(2026, 3));
        assertEquals(2, stats.size());
        assertEquals(2, stats.get(0).sessions(), "同一天两次训练应合并");
        assertEquals(2000.0, stats.get(0).volume(), 1e-9, "两次训练量合计 2000");
        assertEquals(1, stats.get(1).sessions());
        assertFalse(TrainingCalendarService.monthStats(plan, YearMonth.of(2026, 4)).iterator().hasNext());
    }

    @Test
    void lastDaysFillsMissingDatesWithZeros() {
        LocalDate today = LocalDate.of(2026, 3, 10);
        TrainingPlan plan = planWithSessions(today.minusDays(1), today.minusDays(5));
        List<TrainingCalendarService.DayStat> days = TrainingCalendarService.lastDays(plan, today, 7);
        assertEquals(7, days.size());
        assertTrue(days.get(5).trained(), "昨天应有训练");
        assertTrue(days.get(1).trained(), "5 天前应有训练");
        assertFalse(days.get(6).trained(), "今天没有训练记录");
        assertFalse(days.get(0).trained(), "缺失日期 sessions=0");
    }

    @Test
    void loadSummaryComputesAcwrAndLevel() {
        LocalDate today = LocalDate.of(2026, 3, 10);
        TrainingPlan plan = planWithSessions(today, today.minusDays(1));
        TrainingCalendarService.LoadSummary load = TrainingCalendarService.loadSummary(plan, today);

        assertEquals(2000.0, load.acute(), 1e-9);
        assertEquals(500.0, load.chronicWeekly(), 1e-9);
        assertEquals(4.0, load.acwr(), 1e-9);
        assertEquals("calendar.load.high", load.levelKey());

        TrainingCalendarService.LoadSummary empty = TrainingCalendarService.loadSummary(
                new TrainingPlan("空"), today);
        assertEquals(0.0, empty.acwr(), 1e-9);
        assertEquals("calendar.load.none", empty.levelKey());
    }
}
