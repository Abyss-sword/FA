package application.planning;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import application.DomainError;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import util.SimpleJson;

/**
 * {@link PlanSnapshotCodec} 编解码测试（M2 TR-01）：结构对齐 v8 快照、null 保真、非法 JSON 拒绝。
 */
class PlanSnapshotCodecTest {

    private static TrainingSet set(double weight, int reps, Double rpe, Double rir) {
        TrainingSet set = new TrainingSet(weight, reps);
        set.setRestSeconds(90);
        if (rpe != null) {
            set.setRpe(rpe);
        }
        if (rir != null) {
            set.setRir(rir);
        }
        return set;
    }

    private static TrainingPlan plan() {
        TrainingPlan plan = new TrainingPlan("力量计划");
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        plan.addExercise(new Exercise("俯卧撑", MuscleGroup.CHEST, ExerciseType.BODYWEIGHT));
        plan.setPlannedSets("卧推", List.of(set(60.5, 8, 8.0, 2.0), set(60.5, 8, null, null)));
        plan.setPlannedSets("俯卧撑", List.of(set(0, 12, null, null)));
        return plan;
    }

    @Test
    @DisplayName("计划快照结构对齐 v8：version/name/exercises/plannedSets，未知字段写 null")
    void encodesV8SnapshotStructure() {
        String json = PlanSnapshotCodec.encodePlan(plan(), 3);
        Map<String, Object> root = SimpleJson.asObject(SimpleJson.parse(json));
        assertEquals(3, ((Number) root.get("version")).intValue());
        assertEquals("力量计划", root.get("name"));
        List<Object> exercises = SimpleJson.asArray(root.get("exercises"));
        assertEquals(2, exercises.size());

        Map<String, Object> bench = SimpleJson.asObject(exercises.get(0));
        assertEquals("卧推", bench.get("name"));
        assertEquals("CHEST", bench.get("muscleGroup"));
        assertEquals("WEIGHTED", bench.get("exerciseType"));
        List<Object> sets = SimpleJson.asArray(bench.get("plannedSets"));
        assertEquals(2, sets.size());
        Map<String, Object> first = SimpleJson.asObject(sets.get(0));
        assertEquals(60.5, ((Number) first.get("weight")).doubleValue(), 1e-9);
        assertEquals(8, ((Number) first.get("reps")).intValue());
        assertEquals(8.0, ((Number) first.get("rpe")).doubleValue(), 1e-9);
        assertEquals(2.0, ((Number) first.get("rir")).doubleValue(), 1e-9);
        assertEquals(90, ((Number) first.get("restSeconds")).intValue());
        assertEquals(Boolean.FALSE, first.get("warmup"));
        assertEquals(Boolean.FALSE, first.get("failed"));
        Map<String, Object> second = SimpleJson.asObject(sets.get(1));
        assertNull(second.get("rpe"), "未记录 RPE 必须是 null，不能伪造 8");
        assertNull(second.get("rir"), "未记录 RIR 必须是 null，不能伪造 0");
    }

    @Test
    @DisplayName("日程处方编解码：null 字段原样保留（weight/reps/rpe/rir/rest/warmup/failed）")
    void workoutPrescriptionRoundTripKeepsNulls() {
        PlanSnapshotCodec.SetPrescription empty = new PlanSnapshotCodec.SetPrescription(
                null, null, null, null, null, null, null);
        PlanSnapshotCodec.SetPrescription full = new PlanSnapshotCodec.SetPrescription(
                62.5, 10, 9.0, 1.0, 120, Boolean.TRUE, Boolean.FALSE);
        PlanSnapshotCodec.WorkoutPrescription prescription = new PlanSnapshotCodec.WorkoutPrescription(
                "ver-1", "力量计划", "W1D1", "增肌", "DOUBLE_PROGRESSION",
                List.of(new PlanSnapshotCodec.ExercisePrescription("卧推", "CHEST", "WEIGHTED",
                        List.of(empty, full))));
        String json = PlanSnapshotCodec.encodeWorkout(prescription);
        PlanSnapshotCodec.WorkoutPrescription decoded = PlanSnapshotCodec.decodeWorkout(json);
        assertEquals("ver-1", decoded.planVersionId());
        assertEquals("力量计划", decoded.planName());
        assertEquals("W1D1", decoded.name());
        assertEquals("增肌", decoded.focus());
        assertEquals("DOUBLE_PROGRESSION", decoded.progressionRule());
        PlanSnapshotCodec.SetPrescription emptyDecoded = decoded.exercises().get(0).plannedSets().get(0);
        assertNull(emptyDecoded.weightKg());
        assertNull(emptyDecoded.reps());
        assertNull(emptyDecoded.rpe());
        assertNull(emptyDecoded.rir());
        assertNull(emptyDecoded.restSeconds());
        assertNull(emptyDecoded.warmup());
        assertNull(emptyDecoded.failed());
        PlanSnapshotCodec.SetPrescription fullDecoded = decoded.exercises().get(0).plannedSets().get(1);
        assertEquals(62.5, fullDecoded.weightKg(), 1e-9);
        assertEquals(10, fullDecoded.reps().intValue());
        assertEquals(9.0, fullDecoded.rpe(), 1e-9);
        assertEquals(1.0, fullDecoded.rir(), 1e-9);
        assertEquals(120, fullDecoded.restSeconds().intValue());
        assertEquals(Boolean.TRUE, fullDecoded.warmup());
        assertEquals(Boolean.FALSE, fullDecoded.failed());
        assertEquals(json, PlanSnapshotCodec.encodeWorkout(decoded), "编解码应稳定可重现");
    }

    @Test
    @DisplayName("计划快照解码后可还原 TrainingPlan，未知 RPE 保持 null")
    void decodesBackToTrainingPlan() {
        String json = PlanSnapshotCodec.encodePlan(plan(), 1);
        PlanSnapshotCodec.PlanSnapshot snapshot = PlanSnapshotCodec.decodePlan(json);
        assertEquals(1, snapshot.version());
        assertNotNull(snapshot.findExercise("卧推"));
        assertNull(snapshot.findExercise("不存在的动作"));
        TrainingPlan restored = PlanSnapshotCodec.toPlan(snapshot);
        assertEquals("力量计划", restored.getName());
        assertEquals(2, restored.getExercises().size());
        List<TrainingSet> benchSets = restored.getPlannedSets("卧推");
        assertEquals(2, benchSets.size());
        assertEquals(60.5, benchSets.get(0).getWeight(), 1e-9);
        assertEquals(8, benchSets.get(0).getReps());
        assertEquals(8.0, benchSets.get(0).getRpe(), 1e-9);
        assertEquals(2.0, benchSets.get(0).getRir(), 1e-9);
        assertNull(benchSets.get(1).getRpe());
        assertNull(benchSets.get(1).getRir());
    }

    @Test
    @DisplayName("非法 JSON / 空快照抛 DomainError.INVALID，不返回空计划")
    void invalidJsonThrowsDomainError() {
        DomainError notJson = assertThrows(DomainError.class,
                () -> PlanSnapshotCodec.decodePlan("not-json"));
        assertEquals(DomainError.Code.INVALID, notJson.getCode());
        DomainError nullJson = assertThrows(DomainError.class,
                () -> PlanSnapshotCodec.decodePlan((String) null));
        assertEquals(DomainError.Code.INVALID, nullJson.getCode());
        DomainError emptyWorkout = assertThrows(DomainError.class,
                () -> PlanSnapshotCodec.decodeWorkout(""));
        assertEquals(DomainError.Code.INVALID, emptyWorkout.getCode());
        DomainError badVersion = assertThrows(DomainError.class,
                () -> PlanSnapshotCodec.encodePlan(plan(), 0));
        assertEquals(DomainError.Code.INVALID, badVersion.getCode());
        assertTrue(PlanSnapshotCodec.decodePlan("{\"version\":1,\"name\":\"x\",\"exercises\":[]}")
                .exercises().isEmpty());
    }

    @Test
    @DisplayName("按动作名取处方；缺失动作跳过")
    void findsExercisePrescription() {
        PlanSnapshotCodec.PlanSnapshot snapshot = PlanSnapshotCodec.decodePlan(
                PlanSnapshotCodec.encodePlan(plan(), 1));
        PlanSnapshotCodec.WorkoutPrescription day = PlanSnapshotCodec.dayOfWorkout(snapshot, "ver-1",
                "力量计划", "W1D1", "增肌", "LINEAR", List.of("卧推", "不存在"));
        assertEquals(1, day.exercises().size());
        assertEquals("卧推", day.exercises().get(0).name());
        assertEquals("LINEAR", day.progressionRule());
        assertEquals(List.of(), PlanSnapshotCodec.dayOfWorkout(snapshot, null, null, null, null, null,
                null).exercises());
    }
}
