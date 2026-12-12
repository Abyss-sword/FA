package application.sync;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 契约 §3.2 的 SCHEDULE 明文记录（桌面→移动，只读）。
 *
 * <p>确定性：同一 {@code (workoutId, revision)} 的明文必须逐字节稳定；
 * 本记录不包含发布时刻/设备/随机数。{@code publishedAt} 只在能取得稳定的
 * 计划版本时间时输出，否则为 {@code null}（不伪造发布时刻）。</p>
 */
public record SyncScheduleRecord(
        String workoutId,
        String planName,
        String planVersionId,
        int revision,
        String scheduledDate,
        String name,
        String focus,
        String status,
        String publishedAt,
        boolean deleted,
        List<Exercise> exercises,
        List<Candidate> candidates) {

    public static final String FORMAT = "FA-SYNC-SCHEDULE/1";
    public static final String ENTITY_TYPE = "SCHEDULE";
    public static final String ENTITY_TYPE_SESSION = "SESSION";

    public SyncScheduleRecord {
        if (workoutId == null || workoutId.isBlank()) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, "workoutId 不能为空");
        }
        if (planName == null || planName.isBlank()) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, "planName 不能为空");
        }
        if (revision < 1 || revision > 1_000_000) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, "revision 越界");
        }
        if (scheduledDate == null || scheduledDate.isBlank()) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, "scheduledDate 不能为空");
        }
        exercises = exercises == null ? List.of() : List.copyOf(exercises);
        candidates = candidates == null ? null : List.copyOf(candidates);
    }

    /** 一个动作处方。exerciseId 使用桌面动作库稳定字符串 ID；无法解析时为 null。 */
    public record Exercise(String exerciseId, String name, int plannedSets, Integer repsMin,
                           Integer repsMax, List<Set> sets) {
        public Exercise {
            if (name == null || name.isBlank()) {
                throw new SyncException(SyncException.Code.INVALID_RECORD, "动作名称不能为空");
            }
            if (plannedSets < 0) {
                throw new SyncException(SyncException.Code.INVALID_RECORD, "plannedSets 不能为负");
            }
            if (repsMin != null && repsMin < 0 || repsMax != null && repsMax < 0) {
                throw new SyncException(SyncException.Code.INVALID_RECORD, "reps 范围不能为负");
            }
            sets = sets == null ? List.of() : List.copyOf(sets);
        }
    }

    /** 单组处方；未知字段保持 null。 */
    public record Set(int setIndex, Double weightKg, Integer reps, Boolean warmup,
                      Integer restSeconds) {
    }

    /** 可选候选日程。 */
    public record Candidate(String workoutId, String name, String focus, int revision) {
    }

    /** 契约规定字段顺序的确定性明文；candidates 为空时省略（契约标记为可选）。 */
    public String toPlaintextJson() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("format", FORMAT);
        root.put("workoutId", workoutId);
        root.put("planName", planName);
        root.put("planVersionId", planVersionId);
        root.put("revision", revision);
        root.put("scheduledDate", scheduledDate);
        root.put("name", name);
        root.put("focus", focus);
        root.put("status", status);
        root.put("publishedAt", publishedAt);
        root.put("deleted", deleted);
        List<Object> exerciseList = new ArrayList<>();
        for (Exercise exercise : exercises) {
            Map<String, Object> exerciseMap = new LinkedHashMap<>();
            exerciseMap.put("exerciseId", exercise.exerciseId());
            exerciseMap.put("name", exercise.name());
            exerciseMap.put("plannedSets", exercise.plannedSets());
            exerciseMap.put("repsMin", exercise.repsMin());
            exerciseMap.put("repsMax", exercise.repsMax());
            List<Object> setList = new ArrayList<>();
            for (Set set : exercise.sets()) {
                Map<String, Object> setMap = new LinkedHashMap<>();
                setMap.put("setIndex", set.setIndex());
                setMap.put("weightKg", set.weightKg());
                setMap.put("reps", set.reps());
                setMap.put("warmup", set.warmup());
                setMap.put("restSeconds", set.restSeconds());
                setList.add(setMap);
            }
            exerciseMap.put("sets", setList);
            exerciseList.add(exerciseMap);
        }
        root.put("exercises", exerciseList);
        if (candidates != null) {
            List<Object> candidateList = new ArrayList<>();
            for (Candidate candidate : candidates) {
                Map<String, Object> candidateMap = new LinkedHashMap<>();
                candidateMap.put("workoutId", candidate.workoutId());
                candidateMap.put("name", candidate.name());
                candidateMap.put("focus", candidate.focus());
                candidateMap.put("revision", candidate.revision());
                candidateList.add(candidateMap);
            }
            root.put("candidates", candidateList);
        }
        return SyncJson.write(root);
    }

    /** 严格解析 SCHEDULE 明文（测试/跨端互验用）。 */
    public static SyncScheduleRecord fromPlaintextJson(String json) {
        Map<String, Object> root = SyncJson.parseObject(json, "SCHEDULE");
        SyncJson.requireKeys(root, "SCHEDULE", "format", "workoutId", "planName", "planVersionId",
                "revision", "scheduledDate", "name", "focus", "status", "publishedAt", "deleted",
                "exercises");
        if (!FORMAT.equals(SyncJson.requireString(root, "format", "SCHEDULE"))) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, "SCHEDULE 明文格式不匹配");
        }
        List<Exercise> exercises = new ArrayList<>();
        for (Object item : SyncJson.requireList(root, "exercises", "SCHEDULE")) {
            Map<String, Object> exerciseMap = objectOf(item, "exercises[]");
            SyncJson.requireKeys(exerciseMap, "exercise", "exerciseId", "name", "plannedSets",
                    "repsMin", "repsMax", "sets");
            List<Set> sets = new ArrayList<>();
            for (Object setItem : SyncJson.requireList(exerciseMap, "sets", "exercise")) {
                Map<String, Object> setMap = objectOf(setItem, "sets[]");
                SyncJson.requireKeys(setMap, "set", "setIndex", "weightKg", "reps", "warmup",
                        "restSeconds");
                sets.add(new Set(
                        SyncJson.requireInt(setMap, "setIndex", "set", 0, 100_000),
                        SyncJson.optionalDouble(setMap, "weightKg", "set"),
                        SyncJson.optionalInt(setMap, "reps", "set", 0, 100_000),
                        optionalBoolean(setMap, "warmup"),
                        SyncJson.optionalInt(setMap, "restSeconds", "set", 0, 86_400)));
            }
            exercises.add(new Exercise(
                    SyncJson.optionalString(exerciseMap, "exerciseId", "exercise"),
                    SyncJson.requireString(exerciseMap, "name", "exercise"),
                    SyncJson.requireInt(exerciseMap, "plannedSets", "exercise", 0, 100_000),
                    SyncJson.optionalInt(exerciseMap, "repsMin", "exercise", 0, 100_000),
                    SyncJson.optionalInt(exerciseMap, "repsMax", "exercise", 0, 100_000),
                    sets));
        }
        List<Candidate> candidates = null;
        if (root.containsKey("candidates") && root.get("candidates") != null) {
            candidates = new ArrayList<>();
            for (Object item : SyncJson.requireList(root, "candidates", "SCHEDULE")) {
                Map<String, Object> candidateMap = objectOf(item, "candidates[]");
                candidates.add(new Candidate(
                        SyncJson.requireString(candidateMap, "workoutId", "candidate"),
                        SyncJson.optionalString(candidateMap, "name", "candidate"),
                        SyncJson.optionalString(candidateMap, "focus", "candidate"),
                        SyncJson.requireInt(candidateMap, "revision", "candidate", 1,
                                Integer.MAX_VALUE)));
            }
        }
        return new SyncScheduleRecord(
                SyncJson.requireString(root, "workoutId", "SCHEDULE"),
                SyncJson.requireString(root, "planName", "SCHEDULE"),
                SyncJson.optionalString(root, "planVersionId", "SCHEDULE"),
                SyncJson.requireInt(root, "revision", "SCHEDULE", 1, 1_000_000),
                SyncJson.requireString(root, "scheduledDate", "SCHEDULE"),
                SyncJson.optionalString(root, "name", "SCHEDULE"),
                SyncJson.optionalString(root, "focus", "SCHEDULE"),
                SyncJson.optionalString(root, "status", "SCHEDULE"),
                SyncJson.optionalString(root, "publishedAt", "SCHEDULE"),
                SyncJson.requireBoolean(root, "deleted", "SCHEDULE"),
                exercises, candidates);
    }

    private static Map<String, Object> objectOf(Object item, String what) {
        Map<String, Object> wrapped = new LinkedHashMap<>();
        wrapped.put("value", item);
        return SyncJson.requireObject(wrapped, "value", what);
    }

    private static Boolean optionalBoolean(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value == null) {
            return null;
        }
        if (!(value instanceof Boolean flag)) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, key + " 不是布尔值");
        }
        return flag;
    }
}