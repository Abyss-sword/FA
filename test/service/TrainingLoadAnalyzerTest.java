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
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrainingLoadAnalyzerTest {

    private TrainingPlan planWithSessions(LocalDate... dates) {
        TrainingPlan plan = new TrainingPlan("负荷测试");
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        for (LocalDate date : dates) {
            TrainingSession session = new TrainingSession(date);
            session.addRecord(new TrainingRecord(squat, List.of(new TrainingSet(100, 10)), 8, 90));
            plan.addSession(session);
        }
        return plan;
    }

    @Test
    void seriesComputesAcuteAndChronicWindows() {
        LocalDate end = LocalDate.of(2026, 4, 10);
        TrainingPlan plan = planWithSessions(end, end.minusDays(1), end.minusDays(10), end.minusDays(20));
        List<TrainingLoadAnalyzer.LoadPoint> points = TrainingLoadAnalyzer.series(plan, end, 3);

        assertEquals(3, points.size());
        TrainingLoadAnalyzer.LoadPoint last = points.get(2);
        assertEquals(end, last.date());
        assertEquals(2000.0, last.acute(), 1e-9, "7 天窗口应包含最近两次训练");
        assertEquals(1000.0, last.chronic(), 1e-9, "28 天窗口 4 次训练 / 4 = 1000");
        assertEquals(2.0, last.acwr(), 1e-9);
        assertEquals("calendar.load.high", last.levelKey());
    }

    @Test
    void emptyPlanProducesZeroLoads() {
        List<TrainingLoadAnalyzer.LoadPoint> points = TrainingLoadAnalyzer.series(
                new TrainingPlan("空"), LocalDate.of(2026, 4, 10), 5);
        assertEquals(5, points.size());
        for (TrainingLoadAnalyzer.LoadPoint point : points) {
            assertEquals(0.0, point.acute(), 1e-9);
            assertEquals(0.0, point.acwr(), 1e-9);
            assertEquals("calendar.load.none", point.levelKey());
        }
    }
}
