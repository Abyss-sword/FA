package intelligence;

import model.Exercise;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingSession;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoadComponentsTest {

    private final Exercise squat = TestFixtures.weighted("测试深蹲", MuscleGroup.LEGS);
    private final MetricService service = new MetricService(TestFixtures.metaPort("测试深蹲",
            ExerciseMeta.weighted("杠铃", MuscleGroup.LEGS)));

    @Test
    void separatesWorkingSetsTonnageAndSrpe() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TrainingSession session = TestFixtures.session(plan, LocalDate.of(2026, 1, 5),
                TestFixtures.recordWithRpe(squat, 8.0, TestFixtures.set(60, 10)));
        TestFixtures.sessionWithTimes(session, "2026-01-05T18:00:00", "2026-01-05T19:00:00");
        LoadComponents components = service.loadComponents(plan);
        assertEquals(1.0, components.workingSets().value(), 1e-9);
        assertEquals("sets", components.workingSets().unit());
        assertEquals(600.0, components.comparableTonnage().value(), 1e-9);
        assertEquals("kg", components.comparableTonnage().unit());
        assertEquals(480.0, components.srpeLoad().value(), 1e-9);
        assertEquals("RPE*min", components.srpeLoad().unit());
        assertTrue(components.srpeLoad().qualityFlags().contains(QualityFlags.RPE_FROM_RECORD_AVERAGE));
        assertEquals(DataCompleteness.PARTIAL, components.completeness());
    }

    @Test
    void srpeIsNullWhenDurationUnknown() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, LocalDate.of(2026, 1, 5),
                TestFixtures.recordWithRpe(squat, 8.0, TestFixtures.set(60, 10)));
        LoadComponents components = service.loadComponents(plan);
        assertNull(components.srpeLoad().value());
        assertEquals(DataCompleteness.INSUFFICIENT, components.srpeLoad().dataCompleteness());
        assertTrue(components.srpeLoad().qualityFlags().contains(QualityFlags.DURATION_UNKNOWN));
        assertEquals(600.0, components.comparableTonnage().value(), 1e-9);
    }

    @Test
    void srpeIsNullWhenSessionRpeMissing() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TrainingSession session = TestFixtures.session(plan, LocalDate.of(2026, 1, 5),
                TestFixtures.record(squat, TestFixtures.set(60, 10)));
        TestFixtures.sessionWithTimes(session, "2026-01-05T18:00:00", "2026-01-05T19:00:00");
        LoadComponents components = service.loadComponents(plan);
        assertNull(components.srpeLoad().value());
        assertTrue(components.srpeLoad().qualityFlags().contains(QualityFlags.SESSION_RPE_MISSING));
    }

    @Test
    void emptyPlanReturnsAllNullComponents() {
        LoadComponents components = service.loadComponents(new TrainingPlan("空计划"));
        assertNull(components.workingSets().value());
        assertNull(components.comparableTonnage().value());
        assertNull(components.srpeLoad().value());
        assertEquals(DataCompleteness.INSUFFICIENT, components.completeness());
    }
}
