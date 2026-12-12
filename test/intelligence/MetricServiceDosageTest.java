package intelligence;

import model.Exercise;
import model.MuscleGroup;
import model.TrainingPlan;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MetricServiceDosageTest {

    private static final MuscleGroup CHEST = MuscleGroup.CHEST;
    private static final MuscleGroup ARMS = MuscleGroup.ARMS;

    private final Exercise bench = TestFixtures.weighted("卧推测试", CHEST);
    private final Exercise dip = TestFixtures.weighted("双杠测试", ARMS);
    private final ExerciseMetaPort port = name -> switch (name) {
        case "卧推测试" -> Optional.of(new ExerciseMeta(TrackingType.WEIGHT_REPS, "杠铃",
                List.of(CHEST), List.of(ARMS)));
        case "双杠测试" -> Optional.of(new ExerciseMeta(TrackingType.WEIGHT_REPS, "杠铃",
                List.of(ARMS), List.of(CHEST)));
        default -> Optional.empty();
    };
    private final MetricService service = new MetricService(port);

    private TrainingPlan twoDirectTwoIndirect() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, LocalDate.of(2026, 1, 5),
                TestFixtures.record(bench, TestFixtures.set(60, 10), TestFixtures.set(60, 10)),
                TestFixtures.record(dip, TestFixtures.set(0, 10), TestFixtures.set(0, 10)));
        return plan;
    }

    @Test
    void separatesDirectAndIndirectSetDosage() {
        SetDosageReport report = service.setDosage(twoDirectTwoIndirect(), MetricWindow.allHistory(), 0.5);
        SetDosageReport.MuscleDosage chest = report.dosageOf(CHEST);
        assertEquals(2, chest.directSets());
        assertEquals(2, chest.indirectSets());
        assertEquals(3.0, chest.equivalentSets(), 1e-9);
        assertEquals(4, report.workingSets());
        assertEquals(0.5, report.alpha(), 1e-9);
        assertTrue(report.qualityFlags().contains(QualityFlags.RIR_MISSING));
    }

    @Test
    void equivalentSetsCanBeDisabled() {
        SetDosageReport report = service.setDosage(twoDirectTwoIndirect(), MetricWindow.allHistory(), 0.5, false);
        assertEquals(2.0, report.dosageOf(CHEST).equivalentSets(), 1e-9);
        assertTrue(report.qualityFlags().contains(QualityFlags.EQUIVALENT_DISABLED));
    }

    @Test
    void alphaIsConfigurable() {
        SetDosageReport report = service.setDosage(twoDirectTwoIndirect(), MetricWindow.allHistory(), 0.25);
        assertEquals(2.5, report.dosageOf(CHEST).equivalentSets(), 1e-9);
    }

    @Test
    void warmupAndIncompleteSetsAreMarkedSeparately() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, LocalDate.of(2026, 1, 5), TestFixtures.record(bench,
                TestFixtures.warmupSet(40, 10), TestFixtures.set(60, 10),
                TestFixtures.skippedSet(60, 10)));
        SetDosageReport report = service.setDosage(plan, MetricWindow.allHistory());
        assertEquals(1, report.dosageOf(CHEST).directSets());
        assertEquals(1, report.warmupSets());
        assertEquals(1, report.incompleteSets());
        assertTrue(report.qualityFlags().contains(QualityFlags.WARMUP_EXCLUDED));
        assertTrue(report.qualityFlags().contains(QualityFlags.INCOMPLETE_SET_EXCLUDED));
    }

    @Test
    void missingRirSetsAreMarkedWithoutDerivingEffectiveReps() {
        TrainingPlan plan = twoDirectTwoIndirect();
        SetDosageReport report = service.setDosage(plan, MetricWindow.allHistory());
        assertEquals(4, report.missingRirSets());
        assertEquals(4, report.workingSets());
        assertTrue(report.qualityFlags().contains(QualityFlags.RIR_MISSING));
    }

    @Test
    void emptyPlanIsInsufficientNotZeroDosage() {
        SetDosageReport report = service.setDosage(new TrainingPlan("空计划"), MetricWindow.allHistory());
        assertEquals(0, report.workingSets());
        assertEquals(DataCompleteness.INSUFFICIENT, report.completeness());
        assertTrue(report.qualityFlags().contains(QualityFlags.NO_HISTORY));
    }
}
