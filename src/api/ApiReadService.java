package api;

import application.nutrition.NutritionPlanService;
import application.profile.FitnessProfile;
import application.profile.FitnessProfileStore;
import model.BodyMeasurement;
import model.DietEntry;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import storage.BodyDataStorage;
import storage.DatabaseTrainingPlanStorage;
import storage.DietStorage;
import storage.TrainingSessionStorage;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 只读 API 查询：复用应用/存储层，输出白名单字段；不读照片、凭据、密钥、自由文本备注。 */
public final class ApiReadService {

    private final DatabaseTrainingPlanStorage plans = new DatabaseTrainingPlanStorage();
    private final TrainingSessionStorage sessions = new TrainingSessionStorage();
    private final DietStorage diet = new DietStorage();
    private final BodyDataStorage body = new BodyDataStorage();
    private final NutritionPlanService nutrition = new NutritionPlanService();
    private final int maxHistoryDays;

    public ApiReadService(int maxHistoryDays) {
        this.maxHistoryDays = Math.max(1, Math.min(maxHistoryDays, 90));
    }

    /** 今日摘要：计划名、训练完成情况、饮食宏量、最近体重；不返回食物名/照片。 */
    public Map<String, Object> today(LocalDate date, String requestedPlan) {
        LocalDate effective = date == null ? LocalDate.now() : date;
        TrainingPlan plan = loadPlan(requestedPlan);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("date", effective.toString());
        result.put("planName", plan == null ? null : plan.getName());
        // 同日可能并存多条不同来源会话（专业干预 + 自由训练/导入）：今日摘要必须聚合全部，
        // 不能只取当天第一条，否则会漏训练量与组数。
        List<TrainingSession> sessions = plan == null
                ? List.of() : plan.getSessionsByDate(effective);
        int sessionCount = 0;
        int exerciseCount = 0;
        int setCount = 0;
        double volumeKg = 0.0;
        for (TrainingSession session : sessions) {
            if (session == null || session.isEmpty()) {
                continue;
            }
            sessionCount++;
            exerciseCount += session.getRecords().size();
            for (TrainingRecord record : session.getRecords()) {
                setCount += record.getSets().size();
            }
            volumeKg += session.getTotalVolume();
        }
        boolean recorded = sessionCount > 0;
        Map<String, Object> training = new LinkedHashMap<>();
        training.put("recorded", recorded);
        training.put("sessionCount", sessionCount);
        training.put("exerciseCount", exerciseCount);
        training.put("setCount", setCount);
        training.put("volumeKg", round(volumeKg));
        result.put("training", training);

        List<DietEntry> entries = diet.entriesOn(effective);
        Map<String, Object> intake = new LinkedHashMap<>();
        intake.put("entryCount", entries.size());
        intake.put("caloriesKcal", round(entries.stream().mapToDouble(DietEntry::calories).sum()));
        intake.put("proteinG", round(entries.stream().mapToDouble(DietEntry::protein).sum()));
        intake.put("fatG", round(entries.stream().mapToDouble(DietEntry::fat).sum()));
        intake.put("carbsG", round(entries.stream().mapToDouble(DietEntry::carbs).sum()));
        result.put("diet", intake);

        BodyMeasurement latest = null;
        for (BodyMeasurement measurement : body.loadAllBodyData()) {
            if (measurement == null || measurement.getDate() == null
                    || measurement.getWeight() == null || measurement.getDate().isAfter(effective)) {
                continue;
            }
            if (latest == null || measurement.getDate().isAfter(latest.getDate())) {
                latest = measurement;
            }
        }
        Map<String, Object> weight = new LinkedHashMap<>();
        weight.put("available", latest != null);
        weight.put("date", latest == null ? null : latest.getDate().toString());
        weight.put("kg", latest == null ? null : round(latest.getWeight()));
        result.put("latestWeight", weight);
        return result;
    }

    /** 训练历史：最多 maxHistoryDays 天、最多 200 条；只返回动作名/组数/重量，不含备注。 */
    public Map<String, Object> workouts(LocalDate from, LocalDate to, int limit, String requestedPlan) {
        LocalDate end = to == null ? LocalDate.now() : to;
        LocalDate start = from == null ? end.minusDays(6) : from;
        if (start.isAfter(end)) {
            throw new IllegalArgumentException("from 不能晚于 to");
        }
        if (ChronoUnit.DAYS.between(start, end) + 1 > maxHistoryDays) {
            throw new IllegalArgumentException("查询范围超过上限 " + maxHistoryDays + " 天");
        }
        TrainingPlan plan = loadPlan(requestedPlan);
        List<Map<String, Object>> rows = new ArrayList<>();
        if (plan != null) {
            List<TrainingSession> ordered = new ArrayList<>(plan.getSessions());
            ordered.sort(Comparator.comparing(TrainingSession::getDate));
            for (TrainingSession session : ordered) {
                LocalDate date = session.getDate();
                if (date == null || date.isBefore(start) || date.isAfter(end)) {
                    continue;
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("date", date.toString());
                row.put("workoutId", session.getSourceWorkoutUuid() == null
                        || session.getSourceWorkoutUuid().isBlank()
                        ? null : session.getSourceWorkoutUuid());
                row.put("planRevision", session.getSourcePrescriptionRevision() > 0
                        ? session.getSourcePrescriptionRevision() : null);
                row.put("scheduledDate", session.getSourcePlannedDate() == null
                        ? null : session.getSourcePlannedDate().toString());
                row.put("setCount", session.getRecords().stream()
                        .mapToInt(record -> record.getSets().size()).sum());
                row.put("volumeKg", round(session.getTotalVolume()));
                List<Map<String, Object>> exercises = new ArrayList<>();
                for (TrainingRecord record : session.getRecords()) {
                    Map<String, Object> exercise = new LinkedHashMap<>();
                    exercise.put("name", record.getExercise() == null ? null
                            : record.getExercise().getName());
                    exercise.put("setCount", record.getSets().size());
                    exercise.put("topWeightKg", record.getSets().stream()
                            .mapToDouble(set -> set.getWeight()).max().orElse(0.0));
                    exercises.add(exercise);
                }
                row.put("exercises", exercises);
                rows.add(row);
                if (rows.size() >= Math.max(1, Math.min(limit, 200))) {
                    break;
                }
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("from", start.toString());
        result.put("to", end.toString());
        result.put("planName", plan == null ? null : plan.getName());
        result.put("sessions", rows);
        return result;
    }

    /** 指定日期的训练处方：workoutId/planVersionId/revision、动作稳定 ID、处方组和最近一次表现。 */
    public Map<String, Object> prescription(LocalDate date, String requestedPlan) {
        return prescription(date, null, requestedPlan);
    }

    /**
     * 指定日期/指定 workoutId 的训练处方。
     *
     * <p>同日多条日程时不再静默返回第一条：无 workoutId 返回 selectionRequired + candidates，
     * 移动端必须明确选择后再按 workoutId 读取。选中后 UUID/revision/处方来自同一对象。</p>
     */
    public Map<String, Object> prescription(LocalDate date, String workoutId, String requestedPlan) {
        LocalDate effective = date == null ? LocalDate.now() : date;
        TrainingPlan plan = loadPlan(requestedPlan);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("date", effective.toString());
        result.put("available", false);
        result.put("selectionRequired", false);
        result.put("candidates", List.of());
        result.put("planName", plan == null ? null : plan.getName());
        result.put("workoutId", null);
        result.put("planVersionId", null);
        result.put("revision", null);
        result.put("scheduledDate", null);
        result.put("name", null);
        result.put("focus", null);
        result.put("exercises", List.of());
        if (plan == null) {
            return result;
        }
        var scheduled = service.PlannedWorkoutStore.findByUuid(workoutId)
                .filter(item -> plan.getName().equals(item.planName()))
                .orElse(null);
        if (scheduled == null && (workoutId == null || workoutId.isBlank())) {
            var sameDay = service.PlannedWorkoutStore.loadScheduled(plan.getName()).stream()
                    .filter(item -> effective.equals(item.date())).toList();
            if (sameDay.size() > 1) {
                List<Map<String, Object>> candidates = new ArrayList<>();
                for (var item : sameDay) {
                    Map<String, Object> candidate = new LinkedHashMap<>();
                    candidate.put("workoutId", item.uuid());
                    candidate.put("revision", item.revision());
                    candidate.put("scheduledDate", item.date().toString());
                    candidate.put("name", item.name());
                    candidate.put("focus", item.focus());
                    candidate.put("exerciseCount", item.exercises().size());
                    candidates.add(candidate);
                }
                result.put("selectionRequired", true);
                result.put("candidates", candidates);
                return result;
            }
            scheduled = sameDay.isEmpty() ? null : sameDay.get(0);
        }
        if (scheduled == null) {
            return result;
        }
        result.put("available", true);
        result.put("workoutId", scheduled.uuid());
        result.put("planVersionId", scheduled.planVersionId());
        result.put("revision", scheduled.revision());
        result.put("scheduledDate", scheduled.date().toString());
        result.put("name", scheduled.name());
        result.put("focus", scheduled.focus());
        List<Map<String, Object>> exercises = new ArrayList<>();
        if (scheduled.prescriptionJson() != null && !scheduled.prescriptionJson().isBlank()) {
            var prescription = application.planning.PlanSnapshotCodec.decodeWorkout(scheduled.prescriptionJson());
            for (var exercise : prescription.exercises()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("exerciseId", stableExerciseId(exercise.name()));
                row.put("name", exercise.name());
                row.put("muscleGroup", exercise.muscleGroup());
                row.put("exerciseType", exercise.exerciseType());
                List<Map<String, Object>> sets = new ArrayList<>();
                for (var set : exercise.plannedSets()) {
                    Map<String, Object> planned = new LinkedHashMap<>();
                    planned.put("weightKg", set.weightKg());
                    planned.put("reps", set.reps());
                    planned.put("rpe", set.rpe());
                    planned.put("rir", set.rir());
                    planned.put("restSeconds", set.restSeconds());
                    planned.put("warmup", set.warmup());
                    sets.add(planned);
                }
                row.put("plannedSets", sets);
                row.put("lastPerformance", lastPerformance(plan, scheduled.date(), exercise.name()));
                exercises.add(row);
            }
        } else {
            for (var exercise : scheduled.exercises()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("exerciseId", stableExerciseId(exercise.name()));
                row.put("name", exercise.name());
                row.put("muscleGroup", null);
                row.put("exerciseType", null);
                List<Map<String, Object>> sets = new ArrayList<>();
                for (int i = 0; i < exercise.sets(); i++) {
                    Map<String, Object> planned = new LinkedHashMap<>();
                    planned.put("weightKg", exercise.weight());
                    planned.put("reps", exercise.reps());
                    planned.put("rpe", null);
                    planned.put("rir", null);
                    planned.put("restSeconds", null);
                    planned.put("warmup", false);
                    sets.add(planned);
                }
                row.put("plannedSets", sets);
                row.put("lastPerformance", lastPerformance(plan, scheduled.date(), exercise.name()));
                exercises.add(row);
            }
        }
        result.put("exercises", exercises);
        return result;
    }

    private static Map<String, Object> lastPerformance(TrainingPlan plan, LocalDate date, String exerciseName) {
        TrainingSession latest = null;
        TrainingRecord latestRecord = null;
        for (TrainingSession session : plan.getSessions()) {
            if (session.getDate() == null || !session.getDate().isBefore(date)) continue;
            for (TrainingRecord record : session.getRecords()) {
                if (record.getExercise() != null && exerciseName.equals(record.getExercise().getName())) {
                    if (latest == null || session.getDate().isAfter(latest.getDate())) {
                        latest = session;
                        latestRecord = record;
                    }
                }
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("available", latestRecord != null);
        result.put("date", latest == null ? null : latest.getDate().toString());
        if (latestRecord != null) {
            result.put("topWeightKg", round(latestRecord.getSets().stream()
                    .mapToDouble(set -> set.getWeight()).max().orElse(0.0)));
            result.put("sets", latestRecord.getSets().size());
            result.put("reps", latestRecord.getSets().isEmpty() ? 0
                    : latestRecord.getSets().get(latestRecord.getSets().size() - 1).getReps());
        }
        return result;
    }

    private static String stableExerciseId(String name) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest((name == null ? "" : name).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return "ex-" + java.util.HexFormat.of().formatHex(digest).substring(0, 16);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** 当前训练计划动作/计划组，供手机专注训练使用；不含备注。 */
    public Map<String, Object> trainingPlan(String requestedPlan) {
        TrainingPlan plan = loadPlan(requestedPlan);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("planName", plan == null ? null : plan.getName());
        List<Map<String, Object>> exercises = new ArrayList<>();
        if (plan != null) {
            for (var exercise : plan.getExercises()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("name", exercise.getName());
                row.put("muscleGroup", exercise.getMuscleGroup() == null ? null
                        : exercise.getMuscleGroup().name());
                List<Map<String, Object>> sets = new ArrayList<>();
                for (var set : plan.getPlannedSets(exercise.getName())) {
                    Map<String, Object> planned = new LinkedHashMap<>();
                    planned.put("weightKg", round(set.getWeight()));
                    planned.put("reps", set.getReps());
                    sets.add(planned);
                }
                row.put("plannedSets", sets);
                exercises.add(row);
            }
        }
        result.put("exercises", exercises);
        return result;
    }

    /** 当前生效营养目标；没有则 targets=null，不用 0 冒充。 */
    public Map<String, Object> nutritionTargets() {
        Map<String, Object> result = new LinkedHashMap<>();
        var active = nutrition.active();
        if (active.isEmpty()) {
            result.put("available", false);
            result.put("targets", null);
        } else {
            var entry = active.get();
            result.put("available", true);
            Map<String, Object> targets = new LinkedHashMap<>();
            targets.put("caloriesKcal", round(entry.targets().caloriesKcal()));
            targets.put("proteinG", round(entry.targets().proteinG()));
            targets.put("fatG", round(entry.targets().fatG()));
            targets.put("carbsG", round(entry.targets().carbsG()));
            result.put("targets", targets);
            result.put("status", entry.status());
            result.put("updatedAt", entry.decidedAt() == null ? null : entry.decidedAt().toString());
        }
        return result;
    }

    /** 档案最小字段：目标/经验/频率/活动水平/宏量偏好；不返回年龄、性别、身高、医疗标记。 */
    public Map<String, Object> profile() {
        FitnessProfile profile = FitnessProfileStore.load();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("anyProvided", profile.anyProvided());
        result.put("goal", profile.nutrition().goal() == null ? null
                : profile.nutrition().goal().name());
        result.put("experience", profile.experience());
        result.put("trainingGoal", profile.trainingGoal() == null ? null
                : profile.trainingGoal().name());
        result.put("daysPerWeek", profile.daysPerWeek());
        result.put("activityLevel", profile.nutrition().activityLevel() == null ? null
                : profile.nutrition().activityLevel().name());
        result.put("macroPreference", profile.nutrition().macroPreference() == null ? null
                : profile.nutrition().macroPreference().name());
        return result;
    }

    private TrainingPlan loadPlan(String requestedPlan) {
        List<String> names = plans.getAllPlanNames();
        if (names == null || names.isEmpty()) {
            return null;
        }
        String name = requestedPlan == null || requestedPlan.isBlank() ? names.get(0) : requestedPlan.trim();
        if (!plans.planExists(name)) {
            return null;
        }
        TrainingPlan plan = plans.loadPlanDefinition(name);
        if (plan != null) {
            sessions.loadAllSessions(plan);
        }
        return plan;
    }

    private static double round(double value) {
        if (!Double.isFinite(value)) {
            return 0.0;
        }
        return Math.round(value * 100.0) / 100.0;
    }
}
