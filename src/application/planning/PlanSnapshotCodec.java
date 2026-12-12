package application.planning;

import application.DomainError;
import intelligence.JsonText;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingSet;
import util.SimpleJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 训练计划 / 日程处方快照编解码（M2 TR-01）。
 *
 * <p>计划快照结构复用 v8 迁移（{@code storage.migration.V8DomainMigration}）写出的
 * plan_version.snapshot_json 结构：</p>
 * <pre>
 * {
 *   "version": 1,
 *   "name": "计划名",
 *   "exercises": [
 *     {"name": "卧推", "muscleGroup": "CHEST", "exerciseType": "WEIGHTED",
 *      "plannedSets": [{"weight": 60.0, "reps": 8, "rpe": 8.0, "rir": 2.0,
 *                       "restSeconds": 90, "warmup": false, "failed": false}]}
 *   ]
 * }
 * </pre>
 *
 * <p>关键约定：</p>
 * <ul>
 *   <li>未知值一律写 JSON null，不伪造 0/8/空串；</li>
 *   <li>日程处方（planned_workout.prescription_json）在计划快照基础上多带
 *       planVersionId / planName / name / focus / progressionRule，exercises 只含当天动作；</li>
 *   <li>解码失败抛 {@link application.DomainError}（INVALID），不静默返回空计划；</li>
 *   <li>记录内的 List 均做防御性拷贝，复制周/移动日不会共享可变状态。</li>
 * </ul>
 */
public final class PlanSnapshotCodec {

    private PlanSnapshotCodec() {
    }

    /** 单组处方快照；未知字段为 null，不伪造数值。 */
    public record SetPrescription(Double weightKg, Integer reps, Double rpe, Double rir,
                                  Integer restSeconds, Boolean warmup, Boolean failed) {
        public SetPrescription {
            if (weightKg != null && (!Double.isFinite(weightKg) || weightKg < 0)) {
                throw new DomainError(DomainError.Code.INVALID, "处方重量必须是非负有限数");
            }
            if (reps != null && reps < 0) {
                throw new DomainError(DomainError.Code.INVALID, "处方次数不能为负数");
            }
            if (restSeconds != null && restSeconds < 0) {
                throw new DomainError(DomainError.Code.INVALID, "处方休息秒数不能为负数");
            }
        }
    }

    /** 单个动作处方快照；肌群/动作类型可空（旧数据或自定义动作）。 */
    public record ExercisePrescription(String name, String muscleGroup, String exerciseType,
                                       List<SetPrescription> plannedSets) {
        public ExercisePrescription {
            if (name == null || name.isBlank()) {
                throw new DomainError(DomainError.Code.INVALID, "处方动作名称不能为空");
            }
            name = name.trim();
            plannedSets = plannedSets == null ? List.of() : List.copyOf(plannedSets);
        }
    }

    /** 计划级快照（plan_version.snapshot_json）。version 与版本行号一致。 */
    public record PlanSnapshot(int version, String name, List<ExercisePrescription> exercises) {
        public PlanSnapshot {
            if (version < 0) {
                throw new DomainError(DomainError.Code.INVALID, "计划快照 version 不能为负数");
            }
            exercises = exercises == null ? List.of() : List.copyOf(exercises);
        }

        /** 按名称查找动作处方；不存在返回 null。 */
        public ExercisePrescription findExercise(String exerciseName) {
            return PlanSnapshotCodec.findExercise(this, exerciseName);
        }
    }

    /** 单个训练日的处方快照（planned_workout.prescription_json）。 */
    public record WorkoutPrescription(String planVersionId, String planName, String name, String focus,
                                      String progressionRule, List<ExercisePrescription> exercises) {
        public WorkoutPrescription {
            exercises = exercises == null ? List.of() : List.copyOf(exercises);
        }
    }

    /** 把计划编码成计划级快照 JSON；version 由调用方（当前发布版本号）决定。 */
    public static String encodePlan(TrainingPlan plan, int version) {
        if (plan == null) {
            throw new DomainError(DomainError.Code.INVALID, "计划不能为空");
        }
        if (version < 1) {
            throw new DomainError(DomainError.Code.INVALID, "计划快照 version 必须 >= 1");
        }
        return encodePlanSnapshot(new PlanSnapshot(version, plan.getName(), exercisesOf(plan)));
    }

    /** 编码计划级快照。 */
    public static String encodePlanSnapshot(PlanSnapshot snapshot) {
        if (snapshot == null) {
            throw new DomainError(DomainError.Code.INVALID, "计划快照不能为空");
        }
        return JsonText.object()
                .field("version", integerJson(snapshot.version()))
                .field("name", JsonText.quote(snapshot.name()))
                .field("exercises", encodeExercises(snapshot.exercises()))
                .build();
    }

    /** 解码计划级快照；结构非法抛 INVALID。 */
    public static PlanSnapshot decodePlan(String json) {
        Map<String, Object> root = parseObject(json, "计划快照");
        Integer version = integerOrNull(root, "version");
        return new PlanSnapshot(version == null ? 0 : version,
                stringOrNull(root, "name"),
                decodeExercises(root.get("exercises")));
    }

    /** 编码单个训练日处方快照。 */
    public static String encodeWorkout(WorkoutPrescription prescription) {
        if (prescription == null) {
            throw new DomainError(DomainError.Code.INVALID, "日程处方不能为空");
        }
        return JsonText.object()
                .field("planVersionId", JsonText.quote(prescription.planVersionId()))
                .field("planName", JsonText.quote(prescription.planName()))
                .field("name", JsonText.quote(prescription.name()))
                .field("focus", JsonText.quote(prescription.focus()))
                .field("progressionRule", JsonText.quote(prescription.progressionRule()))
                .field("exercises", encodeExercises(prescription.exercises()))
                .build();
    }

    /** 解码单个训练日处方快照；空串/null 抛 INVALID（调用方应先判断是否有快照）。 */
    public static WorkoutPrescription decodeWorkout(String json) {
        Map<String, Object> root = parseObject(json, "日程处方");
        return new WorkoutPrescription(
                stringOrNull(root, "planVersionId"),
                stringOrNull(root, "planName"),
                stringOrNull(root, "name"),
                stringOrNull(root, "focus"),
                stringOrNull(root, "progressionRule"),
                decodeExercises(root.get("exercises")));
    }

    /** 按动作名取计划里的处方；不存在返回 null。 */
    public static ExercisePrescription findExercise(PlanSnapshot snapshot, String exerciseName) {
        if (snapshot == null || exerciseName == null || exerciseName.isBlank()) {
            return null;
        }
        String target = exerciseName.trim();
        for (ExercisePrescription exercise : snapshot.exercises()) {
            if (exercise.name().equals(target)) {
                return exercise;
            }
        }
        return null;
    }

    /**
     * 用计划快照里的动作处方组装一个训练日处方；缺失的动作名跳过（不凭空创造动作）。
     */
    public static WorkoutPrescription dayOfWorkout(PlanSnapshot planSnapshot, String planVersionId,
                                                   String planName, String workoutName, String focus,
                                                   String progressionRule, List<String> exerciseNames) {
        if (planSnapshot == null) {
            throw new DomainError(DomainError.Code.INVALID, "计划快照不能为空");
        }
        List<ExercisePrescription> chosen = new ArrayList<>();
        if (exerciseNames != null) {
            for (String exerciseName : exerciseNames) {
                ExercisePrescription exercise = findExercise(planSnapshot, exerciseName);
                if (exercise != null) {
                    chosen.add(exercise);
                }
            }
        }
        return new WorkoutPrescription(planVersionId, planName, workoutName, focus, progressionRule, chosen);
    }

    /**
     * 把快照还原成可编辑的 {@link TrainingPlan}（兼容/测试用）。
     *
     * <p>还原不是保真的唯一依据：快照里的 null RPE/RIR 在这里因为 TrainingSet 的历史模型
     * 只能留在 null（不写 8）；null 重量按旧约定还原为 0（自重/未知的历史表示）。
     * 需要判断数据是否缺失时读快照 JSON，不要用还原后的对象推断。</p>
     */
    public static TrainingPlan toPlan(PlanSnapshot snapshot) {
        if (snapshot == null || snapshot.name() == null || snapshot.name().isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, "计划快照缺少计划名称");
        }
        TrainingPlan plan = new TrainingPlan(snapshot.name());
        for (ExercisePrescription exercise : snapshot.exercises()) {
            plan.addExercise(new Exercise(exercise.name(),
                    parseMuscleGroup(exercise.muscleGroup()), parseExerciseType(exercise.exerciseType())));
        }
        for (ExercisePrescription exercise : snapshot.exercises()) {
            List<TrainingSet> sets = new ArrayList<>();
            for (SetPrescription set : exercise.plannedSets()) {
                TrainingSet trainingSet = toTrainingSet(set);
                if (trainingSet != null) {
                    sets.add(trainingSet);
                }
            }
            plan.setPlannedSets(exercise.name(), sets);
        }
        return plan;
    }

    /** 计划里某动作的处方；计划中没有该动作时返回 null。 */
    public static ExercisePrescription exerciseOf(TrainingPlan plan, String exerciseName) {
        if (plan == null || exerciseName == null || exerciseName.isBlank()) {
            return null;
        }
        String target = exerciseName.trim();
        Exercise exercise = plan.getExerciseByName(target);
        if (exercise == null) {
            return null;
        }
        List<SetPrescription> sets = new ArrayList<>();
        for (TrainingSet set : plan.getPlannedSets(target)) {
            sets.add(new SetPrescription(set.getWeight(), set.getReps(), set.getRpe(), set.getRir(),
                    set.getRestSeconds(), set.isWarmup(), set.isFailed()));
        }
        return new ExercisePrescription(exercise.getName(), exercise.getMuscleGroup().name(),
                exercise.getExerciseType().name(), sets);
    }

    private static List<ExercisePrescription> exercisesOf(TrainingPlan plan) {
        List<ExercisePrescription> result = new ArrayList<>();
        for (Exercise exercise : plan.getExercises()) {
            ExercisePrescription prescription = exerciseOf(plan, exercise.getName());
            if (prescription != null) {
                result.add(prescription);
            }
        }
        return result;
    }

    private static String encodeExercises(List<ExercisePrescription> exercises) {
        StringBuilder builder = new StringBuilder("[");
        for (int i = 0; i < exercises.size(); i++) {
            if (i > 0) {
                builder.append(',');
            }
            builder.append(encodeExercise(exercises.get(i)));
        }
        return builder.append(']').toString();
    }

    private static String encodeExercise(ExercisePrescription exercise) {
        return JsonText.object()
                .field("name", JsonText.quote(exercise.name()))
                .field("muscleGroup", JsonText.quote(exercise.muscleGroup()))
                .field("exerciseType", JsonText.quote(exercise.exerciseType()))
                .field("plannedSets", encodeSets(exercise.plannedSets()))
                .build();
    }

    private static String encodeSets(List<SetPrescription> sets) {
        StringBuilder builder = new StringBuilder("[");
        for (int i = 0; i < sets.size(); i++) {
            if (i > 0) {
                builder.append(',');
            }
            SetPrescription set = sets.get(i);
            builder.append(JsonText.object()
                    .field("weight", JsonText.number(set.weightKg()))
                    .field("reps", integerJson(set.reps()))
                    .field("rpe", JsonText.number(set.rpe()))
                    .field("rir", JsonText.number(set.rir()))
                    .field("restSeconds", integerJson(set.restSeconds()))
                    .field("warmup", booleanJson(set.warmup()))
                    .field("failed", booleanJson(set.failed()))
                    .build());
        }
        return builder.append(']').toString();
    }

    private static List<ExercisePrescription> decodeExercises(Object raw) {
        List<ExercisePrescription> result = new ArrayList<>();
        for (Object item : SimpleJson.asArray(raw)) {
            Map<String, Object> map = SimpleJson.asObject(item);
            String name = stringOrNull(map, "name");
            if (name == null || name.isBlank()) {
                continue;
            }
            result.add(new ExercisePrescription(name, stringOrNull(map, "muscleGroup"),
                    stringOrNull(map, "exerciseType"), decodeSets(map.get("plannedSets"))));
        }
        return result;
    }

    private static List<SetPrescription> decodeSets(Object raw) {
        List<SetPrescription> result = new ArrayList<>();
        for (Object item : SimpleJson.asArray(raw)) {
            Map<String, Object> map = SimpleJson.asObject(item);
            result.add(new SetPrescription(doubleOrNull(map, "weight"), integerOrNull(map, "reps"),
                    doubleOrNull(map, "rpe"), doubleOrNull(map, "rir"),
                    integerOrNull(map, "restSeconds"), booleanOrNull(map, "warmup"),
                    booleanOrNull(map, "failed")));
        }
        return result;
    }

    private static TrainingSet toTrainingSet(SetPrescription set) {
        if (set == null || set.reps() == null || set.reps() <= 0) {
            return null;
        }
        double weight = set.weightKg() == null ? 0 : set.weightKg();
        TrainingSet trainingSet = new TrainingSet(weight, set.reps());
        if (set.rpe() != null && set.rpe() >= 0 && set.rpe() <= 10) {
            trainingSet.setRpe(set.rpe());
        }
        if (set.rir() != null && set.rir() >= 0 && set.rir() <= 10) {
            trainingSet.setRir(set.rir());
        }
        if (set.restSeconds() != null && set.restSeconds() >= 0) {
            trainingSet.setRestSeconds(set.restSeconds());
        }
        trainingSet.setWarmup(Boolean.TRUE.equals(set.warmup()));
        trainingSet.setFailed(Boolean.TRUE.equals(set.failed()));
        return trainingSet;
    }

    private static MuscleGroup parseMuscleGroup(String name) {
        if (name != null) {
            try {
                return MuscleGroup.valueOf(name);
            } catch (IllegalArgumentException ignored) {
                // 未知肌群按 OTHER 处理，不丢弃动作
            }
        }
        return MuscleGroup.OTHERS;
    }

    private static ExerciseType parseExerciseType(String name) {
        if (name != null) {
            try {
                return ExerciseType.valueOf(name);
            } catch (IllegalArgumentException ignored) {
                // 未知动作类型按历史默认 BODYWEIGHT 处理
            }
        }
        return ExerciseType.BODYWEIGHT;
    }

    private static Map<String, Object> parseObject(String json, String what) {
        if (json == null || json.isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, what + "为空");
        }
        Object parsed;
        try {
            parsed = SimpleJson.parse(json);
        } catch (IllegalArgumentException e) {
            throw new DomainError(DomainError.Code.INVALID, what + "不是合法 JSON：" + e.getMessage(), e);
        }
        if (!(parsed instanceof Map<?, ?>)) {
            throw new DomainError(DomainError.Code.INVALID, what + "不是 JSON 对象");
        }
        return SimpleJson.asObject(parsed);
    }

    private static String stringOrNull(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return text.isBlank() ? null : text;
    }

    private static Double doubleOrNull(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value instanceof Number number) {
            double result = number.doubleValue();
            return Double.isFinite(result) ? result : null;
        }
        if (value instanceof String text) {
            try {
                double result = Double.parseDouble(text.trim());
                return Double.isFinite(result) ? result : null;
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Integer integerOrNull(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Boolean booleanOrNull(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof String text) {
            String trimmed = text.trim();
            if ("true".equalsIgnoreCase(trimmed)) {
                return Boolean.TRUE;
            }
            if ("false".equalsIgnoreCase(trimmed)) {
                return Boolean.FALSE;
            }
        }
        return null;
    }

    private static String integerJson(Integer value) {
        return value == null ? "null" : JsonText.number(value.doubleValue());
    }

    private static String booleanJson(Boolean value) {
        return value == null ? "null" : JsonText.bool(value.booleanValue());
    }
}
