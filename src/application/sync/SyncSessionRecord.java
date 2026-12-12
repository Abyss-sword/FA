package application.sync;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 契约 §3.3 的 SESSION 明文记录（移动→桌面，Lite 内不可变）。
 *
 * <p>{@link #toPlaintextJson()} 按固定字段顺序序列化，数字格式稳定：
 * weightKg 保留小数位（如 {@code 60.0}），RPE/RIR 整数值不带 {@code .0}。
 * 这正是跨语言金标（契约 §2.2）逐字节校验的格式。</p>
 */
public record SyncSessionRecord(
        String sessionUuid,
        String clientId,
        LocalDate sessionDate,
        String planName,
        String workoutUuid,
        LocalDate sourcePlannedDate,
        int prescriptionRevision,
        String title,
        String startedAt,
        String endedAt,
        String zoneId,
        String deviceId,
        String createdAt,
        List<Exercise> exercises) {

    public static final String FORMAT = "FA-SYNC-SESSION/1";

    public SyncSessionRecord {
        if (sessionUuid == null || sessionUuid.isBlank()) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, "sessionUuid 不能为空");
        }
        if (sessionDate == null) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, "sessionDate 不能为空");
        }
        if (planName == null || planName.isBlank()) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, "planName 不能为空");
        }
        if (prescriptionRevision < 0) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, "prescriptionRevision 不能为负");
        }
        exercises = exercises == null ? List.of() : List.copyOf(exercises);
    }

    /** 一个动作及其组级证据。 */
    public record Exercise(int exerciseId, String name, List<Set> sets) {
        public Exercise {
            if (exerciseId < 0) {
                throw new SyncException(SyncException.Code.INVALID_RECORD, "exerciseId 不能为负");
            }
            if (name == null || name.isBlank()) {
                throw new SyncException(SyncException.Code.INVALID_RECORD, "动作名称不能为空");
            }
            sets = sets == null ? List.of() : List.copyOf(sets);
        }
    }

    /** 组级证据；completedAt/rpe/rir 允许缺失，绝不伪造默认值。 */
    public record Set(String setUuid, String clientId, int revision, double weightKg, int reps,
                      boolean completed, String completedAt, Double rpe, Double rir,
                      boolean warmup, boolean failed, int restSeconds) {
        public Set {
            if (revision < 1) {
                throw new SyncException(SyncException.Code.INVALID_RECORD, "组 revision 必须 >= 1");
            }
            if (!Double.isFinite(weightKg) || weightKg < 0) {
                throw new SyncException(SyncException.Code.INVALID_RECORD, "weightKg 非法");
            }
            if (reps < 0) {
                throw new SyncException(SyncException.Code.INVALID_RECORD, "reps 不能为负");
            }
            if (rpe != null && (!Double.isFinite(rpe) || rpe < 0 || rpe > 10)) {
                throw new SyncException(SyncException.Code.INVALID_RECORD, "rpe 越界");
            }
            if (rir != null && (!Double.isFinite(rir) || rir < 0 || rir > 10)) {
                throw new SyncException(SyncException.Code.INVALID_RECORD, "rir 越界");
            }
            if (restSeconds < 0) {
                throw new SyncException(SyncException.Code.INVALID_RECORD, "restSeconds 不能为负");
            }
        }
    }

    /** 契约规定字段顺序的确定性明文。 */
    public String toPlaintextJson() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("format", FORMAT);
        root.put("sessionUuid", sessionUuid);
        root.put("clientId", clientId);
        root.put("sessionDate", sessionDate.toString());
        root.put("planName", planName);
        root.put("workoutUuid", workoutUuid);
        root.put("sourcePlannedDate", sourcePlannedDate == null ? null : sourcePlannedDate.toString());
        root.put("prescriptionRevision", prescriptionRevision);
        root.put("title", title);
        root.put("startedAt", startedAt);
        root.put("endedAt", endedAt);
        root.put("zoneId", zoneId);
        root.put("deviceId", deviceId);
        root.put("createdAt", createdAt);
        List<Object> exerciseList = new ArrayList<>();
        for (Exercise exercise : exercises) {
            Map<String, Object> exerciseMap = new LinkedHashMap<>();
            exerciseMap.put("exerciseId", exercise.exerciseId());
            exerciseMap.put("name", exercise.name());
            List<Object> setList = new ArrayList<>();
            for (Set set : exercise.sets()) {
                Map<String, Object> setMap = new LinkedHashMap<>();
                setMap.put("setUuid", set.setUuid());
                setMap.put("clientId", set.clientId());
                setMap.put("revision", set.revision());
                setMap.put("weightKg", set.weightKg());
                setMap.put("reps", set.reps());
                setMap.put("completed", set.completed());
                setMap.put("completedAt", set.completedAt());
                setMap.put("rpe", set.rpe() == null ? null : SyncJson.number(set.rpe()));
                setMap.put("rir", set.rir() == null ? null : SyncJson.number(set.rir()));
                setMap.put("warmup", set.warmup());
                setMap.put("failed", set.failed());
                setMap.put("restSeconds", set.restSeconds());
                setList.add(setMap);
            }
            exerciseMap.put("sets", setList);
            exerciseList.add(exerciseMap);
        }
        root.put("exercises", exerciseList);
        return SyncJson.write(root);
    }

    /** 严格解析 SESSION 明文；结构非法抛 INVALID_RECORD，不静默补默认值。 */
    public static SyncSessionRecord fromPlaintextJson(String json) {
        Map<String, Object> root = SyncJson.parseObject(json, "SESSION");
        SyncJson.requireKeys(root, "SESSION", "format", "sessionUuid", "clientId", "sessionDate",
                "planName", "workoutUuid", "sourcePlannedDate", "prescriptionRevision", "title",
                "startedAt", "endedAt", "zoneId", "deviceId", "createdAt", "exercises");
        if (!FORMAT.equals(SyncJson.requireString(root, "format", "SESSION"))) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, "SESSION 明文格式不匹配");
        }
        String sessionUuid = SyncJson.requireString(root, "sessionUuid", "SESSION");
        String clientId = SyncJson.optionalString(root, "clientId", "SESSION");
        LocalDate sessionDate = parseDate(root.get("sessionDate"), "sessionDate");
        String planName = SyncJson.requireString(root, "planName", "SESSION");
        String workoutUuid = SyncJson.optionalString(root, "workoutUuid", "SESSION");
        LocalDate sourcePlannedDate = parseOptionalDate(root.get("sourcePlannedDate"),
                "sourcePlannedDate");
        int prescriptionRevision = SyncJson.requireInt(root, "prescriptionRevision", "SESSION",
                0, 1_000_000);
        String title = SyncJson.optionalString(root, "title", "SESSION");
        String startedAt = SyncJson.optionalString(root, "startedAt", "SESSION");
        String endedAt = SyncJson.optionalString(root, "endedAt", "SESSION");
        String zoneId = SyncJson.optionalString(root, "zoneId", "SESSION");
        String deviceId = SyncJson.optionalString(root, "deviceId", "SESSION");
        String createdAt = SyncJson.optionalString(root, "createdAt", "SESSION");
        List<Object> exerciseList = new ArrayList<>(SyncJson.requireList(root, "exercises", "SESSION"));
        List<Exercise> exercises = new ArrayList<>();
        for (Object item : exerciseList) {
            Map<String, Object> exerciseMap = asObject(item, "exercises[]");
            SyncJson.requireKeys(exerciseMap, "exercise", "exerciseId", "name", "sets");
            int exerciseId = SyncJson.requireInt(exerciseMap, "exerciseId", "exercise", 0,
                    Integer.MAX_VALUE);
            String name = SyncJson.requireString(exerciseMap, "name", "exercise");
            List<Set> sets = new ArrayList<>();
            for (Object setItem : SyncJson.requireList(exerciseMap, "sets", "exercise")) {
                Map<String, Object> setMap = asObject(setItem, "sets[]");
                SyncJson.requireKeys(setMap, "set", "setUuid", "clientId", "revision",
                        "weightKg", "reps", "completed", "completedAt", "rpe", "rir", "warmup",
                        "failed", "restSeconds");
                Double weight = SyncJson.optionalDouble(setMap, "weightKg", "set");
                if (weight == null) {
                    throw new SyncException(SyncException.Code.INVALID_RECORD, "set.weightKg 不能为空");
                }
                sets.add(new Set(
                        SyncJson.optionalString(setMap, "setUuid", "set"),
                        SyncJson.optionalString(setMap, "clientId", "set"),
                        SyncJson.requireInt(setMap, "revision", "set", 1, Integer.MAX_VALUE),
                        weight,
                        SyncJson.requireInt(setMap, "reps", "set", 0, 100_000),
                        SyncJson.requireBoolean(setMap, "completed", "set"),
                        SyncJson.optionalString(setMap, "completedAt", "set"),
                        SyncJson.optionalDouble(setMap, "rpe", "set"),
                        SyncJson.optionalDouble(setMap, "rir", "set"),
                        SyncJson.requireBoolean(setMap, "warmup", "set"),
                        SyncJson.requireBoolean(setMap, "failed", "set"),
                        SyncJson.requireInt(setMap, "restSeconds", "set", 0, 86_400)));
            }
            exercises.add(new Exercise(exerciseId, name, sets));
        }
        return new SyncSessionRecord(sessionUuid, clientId, sessionDate, planName, workoutUuid,
                sourcePlannedDate, prescriptionRevision, title, startedAt, endedAt, zoneId,
                deviceId, createdAt, exercises);
    }

    private static Map<String, Object> asObject(Object value, String what) {
        Map<String, Object> wrapped = new LinkedHashMap<>();
        wrapped.put("value", value);
        return SyncJson.requireObject(wrapped, "value", what);
    }

    private static LocalDate parseDate(Object value, String field) {
        if (!(value instanceof String text) || text.isBlank()) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, field + " 不能为空");
        }
        try {
            return LocalDate.parse(text);
        } catch (RuntimeException e) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, field + " 不是合法日期");
        }
    }

    private static LocalDate parseOptionalDate(Object value, String field) {
        if (value == null) {
            return null;
        }
        return parseDate(value, field);
    }
}
