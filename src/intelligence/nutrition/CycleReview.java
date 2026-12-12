package intelligence.nutrition;

import intelligence.DataCompleteness;
import intelligence.JsonText;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 周期复盘输出（ALG-05）：计划快照 vs 真实表现的差异 + 进阶事件 + 非归因说明。
 *
 * <p>差异只陈述事实与口径；未执行计划不等于失败，计划外训练也不等于违约。</p>
 *
 * @param cycleName           周期名称
 * @param start               周期开始日
 * @param end                 周期结束日
 * @param plannedWorkoutCount 计划训练日数
 * @param performedWorkoutCount 实际有完成训练的训练日数
 * @param unplannedWorkoutCount 计划外训练日数
 * @param plannedWorkingSets  计划工作组总数；无计划时为 null
 * @param actualWorkingSets   实际工作组总数
 * @param completionRatio     实际/计划工作组比例；无计划时为 null
 * @param workouts            逐训练日对比
 * @param progressionEvents   进阶事件（外部 + 推导）
 * @param differences         差异说明（人类可读）
 * @param nonAttributionNote  非归因说明
 * @param generatedAt         生成时间
 * @param algorithmVersion    算法版本
 * @param dataCompleteness    数据充分度
 * @param warnings            警告码
 * @param evidenceRefs        证据来源
 */
public record CycleReview(String cycleName, LocalDate start, LocalDate end,
                          int plannedWorkoutCount, int performedWorkoutCount, int unplannedWorkoutCount,
                          Integer plannedWorkingSets, int actualWorkingSets, Double completionRatio,
                          List<WorkoutComparison> workouts, List<ProgressionEvent> progressionEvents,
                          List<String> differences, String nonAttributionNote, LocalDateTime generatedAt,
                          String algorithmVersion, DataCompleteness dataCompleteness,
                          List<String> warnings, List<String> evidenceRefs) {

    public CycleReview {
        if (cycleName == null || cycleName.isBlank()) {
            throw new IllegalArgumentException("周期名称不能为空");
        }
        if (start == null || end == null) {
            throw new IllegalArgumentException("周期起止日期不能为空");
        }
        if (plannedWorkingSets != null && plannedWorkingSets < 0) {
            throw new IllegalArgumentException("计划工作组数不能为负数");
        }
        if (completionRatio != null && (!Double.isFinite(completionRatio) || completionRatio < 0)) {
            throw new IllegalArgumentException("完成率必须是非负有限数或 null");
        }
        workouts = workouts == null ? List.of() : List.copyOf(workouts);
        progressionEvents = progressionEvents == null ? List.of() : List.copyOf(progressionEvents);
        differences = differences == null ? List.of() : List.copyOf(differences);
        nonAttributionNote = nonAttributionNote == null || nonAttributionNote.isBlank()
                ? NutritionFlags.NON_ATTRIBUTION_NOTE : nonAttributionNote.trim();
        generatedAt = generatedAt == null ? LocalDateTime.now() : generatedAt;
        algorithmVersion = algorithmVersion == null || algorithmVersion.isBlank()
                ? NutritionAlgorithmVersion.ALG_05 : algorithmVersion.trim();
        dataCompleteness = dataCompleteness == null ? DataCompleteness.INSUFFICIENT : dataCompleteness;
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
        evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
    }

    /** 单个训练日的计划/实际对比。 */
    public record WorkoutComparison(LocalDate date, String plannedName, boolean performed,
                                    Integer plannedWorkingSets, int actualWorkingSets,
                                    List<ExerciseComparison> exercises, List<String> flags) {
        public WorkoutComparison {
            if (date == null) {
                throw new IllegalArgumentException("对比训练日日期不能为空");
            }
            plannedName = plannedName == null ? "" : plannedName.trim();
            plannedWorkingSets = plannedWorkingSets == null ? null : Math.max(0, plannedWorkingSets);
            actualWorkingSets = Math.max(0, actualWorkingSets);
            exercises = exercises == null ? List.of() : List.copyOf(exercises);
            flags = flags == null ? List.of() : List.copyOf(flags);
        }
    }

    /** 单个动作的计划/实际对比；plannedWorkingSets 为 null 表示计划外动作。 */
    public record ExerciseComparison(String exerciseName, Integer plannedWorkingSets, int actualWorkingSets,
                                     Double plannedWeightKg, Double actualTopWeightKg,
                                     Double plannedVolumeKg, Double actualVolumeKg, String note) {
        public ExerciseComparison {
            if (exerciseName == null || exerciseName.isBlank()) {
                throw new IllegalArgumentException("对比动作名称不能为空");
            }
            exerciseName = exerciseName.trim();
            plannedWorkingSets = plannedWorkingSets == null ? null : Math.max(0, plannedWorkingSets);
            actualWorkingSets = Math.max(0, actualWorkingSets);
            note = note == null ? "" : note.trim();
        }
    }

    /** 序列化为 JSON（字段顺序固定）。 */
    public String toJson() {
        StringBuilder workoutJson = new StringBuilder("[");
        for (int i = 0; i < workouts.size(); i++) {
            if (i > 0) {
                workoutJson.append(',');
            }
            workoutJson.append(workoutToJson(workouts.get(i)));
        }
        workoutJson.append(']');
        StringBuilder eventJson = new StringBuilder("[");
        for (int i = 0; i < progressionEvents.size(); i++) {
            if (i > 0) {
                eventJson.append(',');
            }
            eventJson.append(progressionEvents.get(i).toJson());
        }
        eventJson.append(']');
        return JsonText.object()
                .string("cycleName", cycleName)
                .string("start", start.toString())
                .string("end", end.toString())
                .number("plannedWorkoutCount", plannedWorkoutCount)
                .number("performedWorkoutCount", performedWorkoutCount)
                .number("unplannedWorkoutCount", unplannedWorkoutCount)
                .field("plannedWorkingSets", numberOrNull(plannedWorkingSets))
                .number("actualWorkingSets", actualWorkingSets)
                .number("completionRatio", completionRatio)
                .field("workouts", workoutJson.toString())
                .field("progressionEvents", eventJson.toString())
                .strings("differences", differences)
                .string("nonAttributionNote", nonAttributionNote)
                .string("generatedAt", generatedAt.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME))
                .string("algorithmVersion", algorithmVersion)
                .string("dataCompleteness", dataCompleteness.name())
                .strings("warnings", warnings)
                .strings("evidenceRefs", evidenceRefs)
                .build();
    }

    private static String numberOrNull(Integer value) {
        return value == null ? "null" : value.toString();
    }

    private static String workoutToJson(WorkoutComparison workout) {
        StringBuilder exerciseJson = new StringBuilder("[");
        for (int i = 0; i < workout.exercises().size(); i++) {
            if (i > 0) {
                exerciseJson.append(',');
            }
            ExerciseComparison exercise = workout.exercises().get(i);
            exerciseJson.append(JsonText.object()
                    .string("exerciseName", exercise.exerciseName())
                    .field("plannedWorkingSets", numberOrNull(exercise.plannedWorkingSets()))
                    .number("actualWorkingSets", exercise.actualWorkingSets())
                    .number("plannedWeightKg", exercise.plannedWeightKg())
                    .number("actualTopWeightKg", exercise.actualTopWeightKg())
                    .number("plannedVolumeKg", exercise.plannedVolumeKg())
                    .number("actualVolumeKg", exercise.actualVolumeKg())
                    .string("note", exercise.note())
                    .build());
        }
        exerciseJson.append(']');
        return JsonText.object()
                .string("date", workout.date().toString())
                .string("plannedName", workout.plannedName())
                .bool("performed", workout.performed())
                .field("plannedWorkingSets", numberOrNull(workout.plannedWorkingSets()))
                .number("actualWorkingSets", workout.actualWorkingSets())
                .field("exercises", exerciseJson.toString())
                .strings("flags", workout.flags())
                .build();
    }
}
