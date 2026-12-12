package api;

import application.JsonLite;
import model.Exercise;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import service.PlannedWorkoutStore;
import storage.DatabaseTrainingPlanStorage;
import storage.TrainingSessionStorage;
import storage.TrainingSessionStorage.SyncReceipt;
import util.SimpleJson;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** M6 幂等训练写入：持久化 SyncReceipt 优先，完整字段 canonical hash，时间未知保持缺失。 */
public final class ApiTrainingWriteService {

    public record Applied(int sessionId, String clientId, int revision, boolean alreadyApplied,
                          String payloadHash, String serverSyncedAt) {
    }

    public static final class ConflictException extends RuntimeException {
        private final String code;
        private final int existingRevision;

        public ConflictException(String code, int existingRevision, String message) {
            super(message);
            this.code = code;
            this.existingRevision = existingRevision;
        }

        public String code() {
            return code;
        }

        public int existingRevision() {
            return existingRevision;
        }
    }

    private final DatabaseTrainingPlanStorage plans = new DatabaseTrainingPlanStorage();
    private final TrainingSessionStorage sessions = new TrainingSessionStorage();

    public Applied apply(Map<String, Object> json) {
        String clientId = requireText(json, "clientId", 128);
        int revision = (int) Math.round(SimpleJson.number(json, "revision", 0));
        if (revision < 1) throw new IllegalArgumentException("revision 必须 >= 1");
        LocalDate date = parseDate(SimpleJson.string(json, "date"));

        String payloadHash = canonicalHash(json);
        String suppliedHash = SimpleJson.string(json, "payloadHash");
        if (suppliedHash != null && !suppliedHash.isBlank() && !suppliedHash.equalsIgnoreCase(payloadHash)) {
            throw new IllegalArgumentException("payloadHash 与请求内容不一致");
        }

        // 已成功请求的重放优先于当前处方/计划/日期窗口检查。
        SyncReceipt existingReceipt = sessions.findSyncReceipt(clientId, revision);
        if (existingReceipt != null) {
            return replay(existingReceipt, payloadHash);
        }
        LocalDate today = LocalDate.now();
        if (date.isAfter(today.plusDays(1))) throw new IllegalArgumentException("训练日期不能在未来");
        if (date.isBefore(today.minusDays(60))) throw new IllegalArgumentException("训练日期超过 60 天");

        TrainingPlan plan = loadPlan(SimpleJson.string(json, "planName"));
        if (plan == null) throw new IllegalArgumentException("计划不存在");
        PlannedWorkoutStore.ScheduledWorkout scheduled = validateSchedule(json, plan);

        String receivedAt = Instant.now().toString();
        TrainingSession session = buildSession(json, plan, date, clientId, revision, scheduled);
        TrainingSessionStorage.StrictWriteResult result =
                sessions.saveSessionStrict(plan, session, payloadHash, receivedAt);
        if (result.receipt() != null) {
            return replay(result.receipt(), payloadHash);
        }
        if (result.created()) {
            return new Applied(result.sessionId(), clientId, revision, false, payloadHash, receivedAt);
        }

        // 未创建且没有命中收据：唯一可能是同 clientId 已存在，必须按身份加载；
        // 不再按日期兜底，日期不是会话身份。
        TrainingSession existing = sessions.loadSessionByClientId(plan, clientId);
        if (existing == null) {
            throw new ConflictException("SESSION_CONFLICT", result.existingRevision(),
                    "会话已存在但无法按 clientId 加载，拒绝覆盖");
        }
        if (existing.getClientId() == null || !existing.getClientId().equals(clientId)) {
            throw new ConflictException("SESSION_DATE_CONFLICT", existing.getRevision(),
                    "该日期已有其他训练记录，拒绝覆盖");
        }
        if (existing.getRevision() != revision) {
            throw new ConflictException("REVISION_CONFLICT", existing.getRevision(),
                    "同一 clientId 已有不同 revision，拒绝覆盖");
        }
        String existingHash = canonicalPersisted(existing, plan.getName(), revision);
        String incomingHash = canonicalPersisted(json, plan.getName(), revision);
        if (!existingHash.equals(incomingHash)) {
            throw new ConflictException("PAYLOAD_MISMATCH", existing.getRevision(),
                    "同一 clientId/revision 内容不同，拒绝覆盖");
        }
        SyncReceipt receipt = sessions.saveReceiptIfAbsent(new SyncReceipt(clientId, revision,
                payloadHash, result.sessionId(), plan.getName(), receivedAt));
        return new Applied(result.sessionId(), clientId, revision, true, payloadHash,
                receipt == null ? receivedAt : receipt.receivedAt());
    }

    private static Applied replay(SyncReceipt receipt, String requestHash) {
        if (!receipt.payloadHash().equalsIgnoreCase(requestHash)) {
            throw new ConflictException("PAYLOAD_MISMATCH", receipt.revision(),
                    "该 clientId/revision 已成功提交过不同内容，拒绝覆盖");
        }
        return new Applied(receipt.sessionId(), receipt.clientId(), receipt.revision(), true,
                receipt.payloadHash(), receipt.receivedAt());
    }

    /**
     * 校验移动端提出的 workoutId/planRevision/planVersionId：只按稳定 UUID 找对象，
     * 不要求实际训练日期等于计划日期（延迟/提前训练由 date 单独表达）。
     *
     * @return 绑定的日程对象；没有 workoutId（自由训练）返回 null
     */
    private PlannedWorkoutStore.ScheduledWorkout validateSchedule(Map<String, Object> json,
                                                                   TrainingPlan plan) {
        String workoutId = SimpleJson.string(json, "workoutId");
        if (workoutId == null || workoutId.isBlank()) return null;
        PlannedWorkoutStore.ScheduledWorkout scheduled = PlannedWorkoutStore
                .findByUuid(workoutId.trim())
                .filter(item -> plan.getName().equals(item.planName()))
                .orElse(null);
        if (scheduled == null) {
            throw new ConflictException("WORKOUT_NOT_FOUND", 0, "训练处方不存在、不属于该计划或已删除");
        }
        Object suppliedRevision = json.get("planRevision");
        if (suppliedRevision == null || SimpleJson.number(json, "planRevision", 0) <= 0) {
            throw new IllegalArgumentException("带 workoutId 的同步必须提供 planRevision");
        }
        int expectedRevision = (int) Math.round(SimpleJson.number(json, "planRevision", 0));
        if (expectedRevision != scheduled.revision()) {
            throw new ConflictException("PLAN_REVISION_CONFLICT", scheduled.revision(),
                    "训练处方已更新，请重新读取当日处方");
        }
        String planVersionId = SimpleJson.string(json, "planVersionId");
        if (planVersionId != null && !planVersionId.isBlank()
                && scheduled.planVersionId() != null && !planVersionId.equals(scheduled.planVersionId())) {
            throw new ConflictException("PLAN_VERSION_CONFLICT", scheduled.revision(),
                    "计划版本已变更，请重新读取当日处方");
        }
        return scheduled;
    }

    private TrainingSession buildSession(Map<String, Object> json, TrainingPlan plan, LocalDate date,
                                         String clientId, int revision,
                                         PlannedWorkoutStore.ScheduledWorkout scheduled) {
        TrainingSession session = new TrainingSession(date);
        session.setClientId(clientId);
        session.setUuid(clientId);
        session.setRevision(revision);
        session.setStatus("COMPLETED");
        if (scheduled != null) {
            // 来源字段全部取同一个已校验的日程对象，计划日期与实际训练日期分开保存。
            session.setSourceWorkoutUuid(scheduled.uuid());
            session.setSourcePrescriptionRevision(scheduled.revision());
            session.setSourcePlannedDate(scheduled.date());
        }
        session.setTitle(textOrNull(json, "title") == null ? "" : textOrNull(json, "title"));
        session.setLocalStartedAt(timestampOrNull(json, "startedAt"));
        session.setEndedAt(timestampOrNull(json, "endedAt"));
        session.setZoneId(textOrNull(json, "zoneId"));
        if (session.getLocalStartedAt() != null && session.getEndedAt() != null
                && Instant.parse(session.getEndedAt()).isBefore(Instant.parse(session.getLocalStartedAt()))) {
            throw new IllegalArgumentException("结束时间不能早于开始时间");
        }

        for (Object item : SimpleJson.asArray(json.get("exercises"))) {
            Map<String, Object> exerciseJson = SimpleJson.asObject(item);
            String exerciseName = requireText(exerciseJson, "name", 120);
            Exercise exercise = plan.getExerciseByName(exerciseName);
            if (exercise == null) throw new IllegalArgumentException("计划中不存在动作：" + exerciseName);
            List<TrainingSet> sets = new ArrayList<>();
            for (Object setItem : SimpleJson.asArray(exerciseJson.get("sets"))) {
                Map<String, Object> setJson = SimpleJson.asObject(setItem);
                double weight = SimpleJson.number(setJson, "weightKg", 0);
                int reps = (int) Math.round(SimpleJson.number(setJson, "reps", 0));
                if (weight < 0 || reps < 0) throw new IllegalArgumentException("重量/次数不能为负");
                if (reps == 0) continue;
                boolean completed = Boolean.TRUE.equals(setJson.get("completed"));
                TrainingSet set = new TrainingSet(weight, reps);
                set.setClientId(textOrEmpty(setJson, "clientId"));
                set.setUuid(textOrEmpty(setJson, "uuid"));
                set.setRevision((int) Math.max(1, Math.round(SimpleJson.number(setJson, "revision", 1))));
                set.setState(completed ? TrainingSet.STATE_COMPLETED : TrainingSet.STATE_PLANNED);
                // 组级实际完成时间：客户端提供才记录；未知保持 null，绝不用同步时间替代。
                set.setCompletedAt(completed ? timestampOrNull(setJson, "completedAt") : null);
                Double rpe = optionalNumber(setJson, "rpe");
                Double rir = optionalNumber(setJson, "rir");
                if (rpe != null) set.setRpe(rpe);
                if (rir != null) set.setRir(rir);
                sets.add(set);
            }
            if (sets.isEmpty()) continue;
            session.addRecord(new TrainingRecord(exercise, sets, 0.0, 0.0));
        }
        if (session.getRecords().isEmpty()) throw new IllegalArgumentException("至少需要一组已完成训练");
        return session;
    }

    /** 请求的完整业务哈希（含处方关联、真实时间、组级完成时间/RPE/RIR）。 */
    public static String canonicalHash(Map<String, Object> json) {
        return sha256(JsonLite.write(requestCanonical(json)));
    }

    public static String canonicalHash(Map<String, Object> json, String fallbackPlanName) {
        Map<String, Object> canonical = requestCanonical(json);
        if (canonical.get("planName") == null && fallbackPlanName != null) {
            canonical.put("planName", fallbackPlanName);
        }
        return sha256(JsonLite.write(canonical));
    }

    /** 仅持久化字段（legacy 会话补收据时用，不含处方关联字段）。 */
    private static String canonicalPersisted(Map<String, Object> json, String planName, int revision) {
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("clientId", SimpleJson.string(json, "clientId").trim());
        canonical.put("revision", revision);
        canonical.put("date", SimpleJson.string(json, "date"));
        canonical.put("planName", planName);
        putPersistedBody(canonical, json, revision);
        return sha256(JsonLite.write(canonical));
    }

    private static String canonicalPersisted(TrainingSession session, String planName, int revision) {
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("clientId", session.getClientId());
        canonical.put("revision", revision);
        canonical.put("date", session.getDate().toString());
        canonical.put("planName", planName);
        canonical.put("workoutId", emptyToNull(session.getSourceWorkoutUuid()));
        canonical.put("planRevision", session.getSourcePrescriptionRevision() > 0
                ? session.getSourcePrescriptionRevision() : null);
        canonical.put("title", emptyToNull(session.getTitle()));
        canonical.put("startedAt", session.getLocalStartedAt());
        canonical.put("endedAt", session.getEndedAt());
        canonical.put("zoneId", emptyToNull(session.getZoneId()));
        List<Object> exercises = new ArrayList<>();
        for (TrainingRecord record : session.getRecords()) {
            Map<String, Object> exercise = new LinkedHashMap<>();
            exercise.put("name", record.getExercise() == null ? null : record.getExercise().getName());
            List<Object> sets = new ArrayList<>();
            for (TrainingSet set : record.getSets()) {
                if (TrainingSet.STATE_SKIPPED.equals(set.getState())) continue;
                sets.add(setCanonical(set.getWeight(), set.getReps(),
                        !TrainingSet.STATE_PLANNED.equals(set.getState()), set.getClientId(),
                        set.getUuid(), set.getRevision(), set.getCompletedAt(), set.getRpe(), set.getRir()));
            }
            exercise.put("sets", sets);
            exercises.add(exercise);
        }
        canonical.put("exercises", exercises);
        return sha256(JsonLite.write(canonical));
    }

    private static Map<String, Object> requestCanonical(Map<String, Object> json) {
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("clientId", SimpleJson.string(json, "clientId").trim());
        canonical.put("revision", (int) Math.round(SimpleJson.number(json, "revision", 0)));
        canonical.put("date", SimpleJson.string(json, "date"));
        canonical.put("planName", textOrNull(json, "planName"));
        canonical.put("workoutId", textOrNull(json, "workoutId"));
        canonical.put("planVersionId", textOrNull(json, "planVersionId"));
        canonical.put("planRevision", optionalNumber(json, "planRevision"));
        canonical.put("title", textOrNull(json, "title"));
        canonical.put("startedAt", timestampOrNull(json, "startedAt"));
        canonical.put("endedAt", timestampOrNull(json, "endedAt"));
        canonical.put("zoneId", textOrNull(json, "zoneId"));
        List<Object> exercises = new ArrayList<>();
        for (Object item : SimpleJson.asArray(json.get("exercises"))) {
            Map<String, Object> exerciseJson = SimpleJson.asObject(item);
            List<Object> sets = new ArrayList<>();
            for (Object setItem : SimpleJson.asArray(exerciseJson.get("sets"))) {
                Map<String, Object> setJson = SimpleJson.asObject(setItem);
                int reps = (int) Math.round(SimpleJson.number(setJson, "reps", 0));
                if (reps == 0) continue;
                boolean completed = Boolean.TRUE.equals(setJson.get("completed"));
                sets.add(setCanonical(SimpleJson.number(setJson, "weightKg", 0), reps, completed,
                        textOrNull(setJson, "clientId"), textOrNull(setJson, "uuid"),
                        (int) Math.max(1, Math.round(SimpleJson.number(setJson, "revision", 1))),
                        completed ? timestampOrNull(setJson, "completedAt") : null,
                        optionalNumber(setJson, "rpe"), optionalNumber(setJson, "rir")));
            }
            if (sets.isEmpty()) continue;
            Map<String, Object> exercise = new LinkedHashMap<>();
            exercise.put("name", textOrNull(exerciseJson, "name"));
            exercise.put("sets", sets);
            exercises.add(exercise);
        }
        canonical.put("exercises", exercises);
        return canonical;
    }

    private static void putPersistedBody(Map<String, Object> canonical, Map<String, Object> json,
                                         int revision) {
        canonical.put("workoutId", textOrNull(json, "workoutId"));
        canonical.put("planRevision", optionalNumber(json, "planRevision"));
        canonical.put("title", textOrNull(json, "title"));
        canonical.put("startedAt", timestampOrNull(json, "startedAt"));
        canonical.put("endedAt", timestampOrNull(json, "endedAt"));
        canonical.put("zoneId", textOrNull(json, "zoneId"));
        List<Object> exercises = new ArrayList<>();
        for (Object item : SimpleJson.asArray(json.get("exercises"))) {
            Map<String, Object> exerciseJson = SimpleJson.asObject(item);
            List<Object> sets = new ArrayList<>();
            for (Object setItem : SimpleJson.asArray(exerciseJson.get("sets"))) {
                Map<String, Object> setJson = SimpleJson.asObject(setItem);
                int reps = (int) Math.round(SimpleJson.number(setJson, "reps", 0));
                if (reps == 0) continue;
                boolean completed = Boolean.TRUE.equals(setJson.get("completed"));
                sets.add(setCanonical(SimpleJson.number(setJson, "weightKg", 0), reps, completed,
                        textOrNull(setJson, "clientId"), textOrNull(setJson, "uuid"),
                        (int) Math.max(1, Math.round(SimpleJson.number(setJson, "revision", 1))),
                        completed ? timestampOrNull(setJson, "completedAt") : null,
                        optionalNumber(setJson, "rpe"), optionalNumber(setJson, "rir")));
            }
            if (sets.isEmpty()) continue;
            Map<String, Object> exercise = new LinkedHashMap<>();
            exercise.put("name", textOrNull(exerciseJson, "name"));
            exercise.put("sets", sets);
            exercises.add(exercise);
        }
        canonical.put("exercises", exercises);
    }

    private static Map<String, Object> setCanonical(double weight, int reps, boolean completed,
                                                     String clientId, String uuid, int revision,
                                                     String completedAt, Double rpe, Double rir) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("weightKg", weight);
        item.put("reps", reps);
        item.put("completed", completed);
        item.put("clientId", emptyToNull(clientId));
        item.put("uuid", emptyToNull(uuid));
        item.put("revision", revision);
        item.put("completedAt", completedAt);
        item.put("rpe", rpe);
        item.put("rir", rir);
        return item;
    }

    private TrainingPlan loadPlan(String requestedPlan) {
        List<String> names = plans.getAllPlanNames();
        if (names == null || names.isEmpty()) return null;
        String name = requestedPlan == null || requestedPlan.isBlank() ? names.get(0) : requestedPlan.trim();
        if (!plans.planExists(name)) return null;
        return plans.loadPlanDefinition(name);
    }

    private static String requireText(Map<String, Object> json, String key, int max) {
        String value = SimpleJson.string(json, key);
        if (value == null || value.isBlank()) throw new IllegalArgumentException(key + " 不能为空");
        value = value.trim();
        if (value.length() > max) throw new IllegalArgumentException(key + " 过长");
        return value;
    }

    private static String textOrNull(Map<String, Object> json, String key) {
        return emptyToNull(SimpleJson.string(json, key));
    }

    private static String emptyToNull(String value) {
        if (value == null) return null;
        value = value.trim();
        return value.isEmpty() ? null : value;
    }

    private static String textOrEmpty(Map<String, Object> json, String key) {
        String value = SimpleJson.string(json, key);
        return value == null ? "" : value.trim();
    }

    private static Double optionalNumber(Map<String, Object> json, String key) {
        if (!json.containsKey(key) || json.get(key) == null) return null;
        double value = SimpleJson.number(json, key, 0);
        return value;
    }

    private static String timestampOrNull(Map<String, Object> json, String key) {
        String raw = SimpleJson.string(json, key);
        if (raw == null || raw.isBlank()) return null;
        try {
            return Instant.parse(raw.trim()).toString();
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException(key + " 必须是 ISO-8601 UTC 时间");
        }
    }

    private static LocalDate parseDate(String text) {
        if (text == null || text.isBlank()) throw new IllegalArgumentException("date 不能为空");
        try {
            return LocalDate.parse(text.trim());
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("日期格式必须为 yyyy-MM-dd");
        }
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
