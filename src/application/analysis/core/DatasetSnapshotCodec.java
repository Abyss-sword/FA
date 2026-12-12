package application.analysis.core;

import intelligence.JsonText;
import storage.StorageException;
import util.SimpleJson;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 分析数据集快照的受控版本化编解码（3.3 硬化 A：替换 Java 原生序列化）。
 *
 * <p>载荷是固定白名单的版本化 JSON：读取端只按字段构造新对象，绝不执行反序列化代码，
 * 不存在 {@code ObjectInputStream}/{@code ObjectOutputStream} 路径。解码时依次校验：</p>
 * <ul>
 *   <li>载荷大小 ≤ {@link #MAX_BYTES}；</li>
 *   <li>format/schemaVersion 精确匹配；</li>
 *   <li>datasetVersion 与调用方期望相等；</li>
 *   <li>SHA-256 与期望相等（期望非空时）；</li>
 *   <li>顶层字段与嵌套字段白名单/必填项完整，未知顶层字段一律拒绝；</li>
 *   <li>计划身份（顶层 planName/planUuid 与 planInfo）一致；</li>
 *   <li>记录数（sets 行数）等于期望且等于 counts.totalSets；</li>
 *   <li>counts 可由 sets/sessions 重新计算并一致（不允许自相矛盾的汇总）。</li>
 * </ul>
 *
 * <p>任一校验失败抛 {@link StorageException}，调用方据此给出降级状态，不伪造数据。</p>
 */
public final class DatasetSnapshotCodec {

    public static final String FORMAT = "FITNESSANALYZER-ANALYSIS-DATASET";
    public static final int SCHEMA_VERSION = 2;
    public static final int MAX_BYTES = 32 * 1024 * 1024;

    /** 解码结果：dataset 只由固定字段构造；sha256/bytes 供存储层比对。 */
    public record Decoded(AnalysisDataset dataset, int schemaVersion, String sha256, int bytes) {
    }

    private static final Set<String> TOP_LEVEL_FIELDS = Set.of(
            "format", "schemaVersion", "datasetVersion", "planName", "planUuid", "generatedAt",
            "planInfo", "exercises", "sessions", "records", "sets", "counts",
            "measurements", "diets");

    private static final Set<String> PLAN_INFO_FIELDS = Set.of(
            "planUuid", "planName", "versionId", "versionNumber", "versionCreatedAt");
    private static final Set<String> EXERCISE_FIELDS = Set.of(
            "id", "name", "muscleGroup", "exerciseType", "source", "catalogExerciseId");
    private static final Set<String> SESSION_FIELDS = Set.of(
            "id", "clientId", "date", "title", "status", "revision", "startedAt", "endedAt",
            "zoneId", "source");
    private static final Set<String> RECORD_FIELDS = Set.of(
            "id", "sessionId", "exerciseId", "recordRpe", "velocity", "restSeconds");
    private static final Set<String> SET_FIELDS = Set.of(
            "id", "sessionId", "recordId", "exerciseId", "exerciseName", "date", "setIndex",
            "weightKg", "reps", "warmup", "state", "rawRpe", "effectiveRpe", "rir", "restSeconds",
            "failed", "revision", "completedAt", "effective", "volumeKg", "source");
    private static final Set<String> COUNTS_FIELDS = Set.of(
            "totalSets", "effectiveWorkingSets", "warmupSets", "skippedSets", "pendingSets",
            "effectiveSessions", "distinctTrainingDays", "effectiveExercises", "effectiveVolumeKg",
            "rpeSamples", "averageRpe");
    private static final Set<String> MEASUREMENT_FIELDS = Set.of("id", "kind", "date", "value", "unit");
    private static final Set<String> DIET_FIELDS = Set.of(
            "id", "date", "meal", "name", "provenance", "calories", "proteinG", "carbsG", "fatG");

    private DatasetSnapshotCodec() {
    }

    /** 编码为确定性 JSON（字段顺序固定、数值去尾零、null 不写 0）。 */
    public static String encode(AnalysisDataset dataset) {
        if (dataset == null) {
            throw new StorageException("数据集快照不能为空");
        }
        StringBuilder json = new StringBuilder(2048);
        json.append('{');
        appendField(json, "format", JsonText.quote(FORMAT), true);
        appendField(json, "schemaVersion", Integer.toString(SCHEMA_VERSION), false);
        appendField(json, "datasetVersion", JsonText.quote(dataset.datasetVersion()), false);
        appendField(json, "planName", JsonText.quote(dataset.planName()), false);
        appendField(json, "planUuid", JsonText.quote(dataset.planUuid()), false);
        appendField(json, "generatedAt", JsonText.quote(dataset.generatedAt().toString()), false);
        appendField(json, "planInfo", encodePlanInfo(dataset.planInfo()), false);
        appendField(json, "exercises", encodeExercises(dataset.exercises()), false);
        appendField(json, "sessions", encodeSessions(dataset.sessions()), false);
        appendField(json, "records", encodeRecords(dataset.records()), false);
        appendField(json, "sets", encodeSets(dataset.sets()), false);
        appendField(json, "counts", encodeCounts(dataset.counts()), false);
        appendField(json, "measurements", encodeMeasurements(dataset.measurements()), false);
        appendField(json, "diets", encodeDiets(dataset.diets()), false);
        return json.append('}').toString();
    }

    public static String sha256(String payload) {
        if (payload == null) {
            throw new StorageException("数据集载荷不能为空");
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new StorageException("计算数据集载荷摘要失败", e);
        }
    }

    /**
     * 解码并校验载荷；只构造新对象，不执行任何序列化恢复逻辑。
     *
     * @param expectedDatasetVersion 期望的数据版本；非 null 时必须相等
     * @param expectedSha256         期望摘要；非空时必须相等
     * @param expectedRecordCount    期望记录数（sets 行数）；>=0 时必须相等
     */
    public static Decoded decode(String payload, String expectedDatasetVersion,
                                 String expectedSha256, long expectedRecordCount) {
        if (payload == null || payload.isBlank()) {
            throw new StorageException("数据集载荷为空");
        }
        int bytes = payload.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > MAX_BYTES) {
            throw new StorageException("数据集载荷超过大小上限：" + bytes + " > " + MAX_BYTES);
        }
        String sha256 = sha256(payload);
        if (expectedSha256 != null && !expectedSha256.isBlank()
                && !sha256.equalsIgnoreCase(expectedSha256.trim())) {
            throw new StorageException("数据集载荷摘要不匹配");
        }
        Object parsed;
        try {
            parsed = SimpleJson.parse(payload);
        } catch (RuntimeException e) {
            throw new StorageException("数据集载荷不是合法 JSON", e);
        }
        if (!(parsed instanceof Map<?, ?>)) {
            throw new StorageException("数据集载荷顶层必须是对象");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> root = (Map<String, Object>) parsed;
        for (String key : root.keySet()) {
            if (!TOP_LEVEL_FIELDS.contains(key)) {
                throw new StorageException("数据集载荷包含未知顶层字段：" + key);
            }
        }
        for (String key : TOP_LEVEL_FIELDS) {
            if (!root.containsKey(key)) {
                throw new StorageException("数据集载荷缺少必填字段：" + key);
            }
        }
        String format = requireString(root, "format");
        if (!FORMAT.equals(format)) {
            throw new StorageException("数据集载荷格式不支持：" + format);
        }
        int schemaVersion = requireInt(root, "schemaVersion");
        if (schemaVersion != SCHEMA_VERSION) {
            throw new StorageException("数据集载荷 schemaVersion 不支持：" + schemaVersion);
        }
        String datasetVersion = requireString(root, "datasetVersion");
        if (datasetVersion.isBlank()) {
            throw new StorageException("数据集载荷 datasetVersion 为空");
        }
        if (expectedDatasetVersion != null && !datasetVersion.equals(expectedDatasetVersion)) {
            throw new StorageException("数据集版本不匹配：" + datasetVersion + " != "
                    + expectedDatasetVersion);
        }
        String planName = requireString(root, "planName");
        String planUuid = requireString(root, "planUuid");
        Instant generatedAt = requireInstant(root, "generatedAt");
        AnalysisDataset.PlanInfo planInfo = decodePlanInfo(nested(root, "planInfo", "planInfo",
                PLAN_INFO_FIELDS));
        if (!planInfo.planName().isBlank() && !planInfo.planName().equals(planName)) {
            throw new StorageException("数据集载荷计划名称与 planInfo 不一致");
        }
        if (!planInfo.planUuid().isBlank() && !planInfo.planUuid().equals(planUuid)) {
            throw new StorageException("数据集载荷计划 uuid 与 planInfo 不一致");
        }
        List<AnalysisDataset.ExerciseInfo> exercises = decodeExercises(requireArray(root, "exercises"));
        List<AnalysisDataset.SessionInfo> sessions = decodeSessions(requireArray(root, "sessions"));
        List<AnalysisDataset.RecordInfo> records = decodeRecords(requireArray(root, "records"));
        List<AnalysisDataset.SetInfo> sets = decodeSets(requireArray(root, "sets"));
        AnalysisDataset.Counts counts = decodeCounts(nested(root, "counts", "counts", COUNTS_FIELDS));
        List<AnalysisDataset.MeasurementInfo> measurements =
                decodeMeasurements(requireArray(root, "measurements"));
        List<AnalysisDataset.DietInfo> diets = decodeDiets(requireArray(root, "diets"));
        if (expectedRecordCount >= 0 && sets.size() != expectedRecordCount) {
            throw new StorageException("数据集记录数与期望不一致：" + sets.size() + " != "
                    + expectedRecordCount);
        }
        if (counts.totalSets() != sets.size()) {
            throw new StorageException("数据集 counts.totalSets 与 sets 行数不一致");
        }
        DatasetStats stats = DatasetStats.of(sets, sessions);
        assertCountsEqual(counts, stats.counts());
        AnalysisDataset dataset = new AnalysisDataset(datasetVersion, planName, planUuid, generatedAt,
                exercises, sessions, records, sets, counts, stats.firstDate(), stats.lastDate(),
                stats.historyDays(), planInfo, measurements, diets);
        return new Decoded(dataset, schemaVersion, sha256, bytes);
    }

    private static void assertCountsEqual(AnalysisDataset.Counts stored, AnalysisDataset.Counts actual) {
        if (stored.totalSets() != actual.totalSets()
                || stored.effectiveWorkingSets() != actual.effectiveWorkingSets()
                || stored.warmupSets() != actual.warmupSets()
                || stored.skippedSets() != actual.skippedSets()
                || stored.pendingSets() != actual.pendingSets()
                || stored.effectiveSessions() != actual.effectiveSessions()
                || stored.distinctTrainingDays() != actual.distinctTrainingDays()
                || stored.effectiveExercises() != actual.effectiveExercises()
                || stored.rpeSamples() != actual.rpeSamples()
                || Math.abs(stored.effectiveVolumeKg() - actual.effectiveVolumeKg()) > 1e-9
                || !sameDouble(stored.averageRpe(), actual.averageRpe())) {
            throw new StorageException("数据集 counts 无法由 sets/sessions 重算一致");
        }
    }

    private static boolean sameDouble(Double left, Double right) {
        if (left == null || right == null) {
            return left == null && right == null;
        }
        return Math.abs(left - right) <= 1e-9;
    }

    private static String encodePlanInfo(AnalysisDataset.PlanInfo info) {
        return JsonText.object()
                .string("planUuid", info.planUuid())
                .string("planName", info.planName())
                .string("versionId", info.versionId())
                .field("versionNumber", info.versionNumber() == null ? "null"
                        : Integer.toString(info.versionNumber()))
                .string("versionCreatedAt", info.versionCreatedAt())
                .build();
    }

    private static String encodeExercises(List<AnalysisDataset.ExerciseInfo> values) {
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            AnalysisDataset.ExerciseInfo value = values.get(i);
            if (i > 0) json.append(',');
            json.append(JsonText.object()
                    .string("id", value.id())
                    .string("name", value.name())
                    .string("muscleGroup", value.muscleGroup())
                    .string("exerciseType", value.exerciseType())
                    .string("source", value.source())
                    .string("catalogExerciseId", value.catalogExerciseId())
                    .build());
        }
        return json.append(']').toString();
    }

    private static String encodeSessions(List<AnalysisDataset.SessionInfo> values) {
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            AnalysisDataset.SessionInfo value = values.get(i);
            if (i > 0) json.append(',');
            json.append(JsonText.object()
                    .string("id", value.id())
                    .string("clientId", value.clientId())
                    .field("date", JsonText.quote(value.date().toString()))
                    .string("title", value.title())
                    .string("status", value.status())
                    .field("revision", Integer.toString(value.revision()))
                    .string("startedAt", value.startedAt())
                    .string("endedAt", value.endedAt())
                    .string("zoneId", value.zoneId())
                    .string("source", value.source())
                    .string("sourceWorkoutUuid", value.sourceWorkoutUuid())
                    .number("sourcePrescriptionRevision", value.sourcePrescriptionRevision())
                    .build());
        }
        return json.append(']').toString();
    }

    private static String encodeRecords(List<AnalysisDataset.RecordInfo> values) {
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            AnalysisDataset.RecordInfo value = values.get(i);
            if (i > 0) json.append(',');
            json.append(JsonText.object()
                    .string("id", value.id())
                    .string("sessionId", value.sessionId())
                    .string("exerciseId", value.exerciseId())
                    .field("recordRpe", JsonText.number(value.recordRpe()))
                    .field("velocity", JsonText.number(value.velocity()))
                    .field("restSeconds", Integer.toString(value.restSeconds()))
                    .build());
        }
        return json.append(']').toString();
    }

    private static String encodeSets(List<AnalysisDataset.SetInfo> values) {
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            AnalysisDataset.SetInfo value = values.get(i);
            if (i > 0) json.append(',');
            json.append(JsonText.object()
                    .string("id", value.id())
                    .string("sessionId", value.sessionId())
                    .string("recordId", value.recordId())
                    .string("exerciseId", value.exerciseId())
                    .string("exerciseName", value.exerciseName())
                    .field("date", JsonText.quote(value.date().toString()))
                    .field("setIndex", Integer.toString(value.setIndex()))
                    .field("weightKg", JsonText.number(value.weightKg()))
                    .field("reps", Integer.toString(value.reps()))
                    .bool("warmup", value.warmup())
                    .string("state", value.state())
                    .field("rawRpe", JsonText.number(value.rawRpe()))
                    .field("effectiveRpe", JsonText.number(value.effectiveRpe()))
                    .field("rir", JsonText.number(value.rir()))
                    .field("restSeconds", Integer.toString(value.restSeconds()))
                    .bool("failed", value.failed())
                    .field("revision", Integer.toString(value.revision()))
                    .field("completedAt", JsonText.quote(value.completedAt()))
                    .bool("effective", value.effective())
                    .field("volumeKg", JsonText.number(value.volumeKg()))
                    .string("source", value.source())
                    .build());
        }
        return json.append(']').toString();
    }

    private static String encodeCounts(AnalysisDataset.Counts value) {
        return JsonText.object()
                .field("totalSets", Integer.toString(value.totalSets()))
                .field("effectiveWorkingSets", Integer.toString(value.effectiveWorkingSets()))
                .field("warmupSets", Integer.toString(value.warmupSets()))
                .field("skippedSets", Integer.toString(value.skippedSets()))
                .field("pendingSets", Integer.toString(value.pendingSets()))
                .field("effectiveSessions", Integer.toString(value.effectiveSessions()))
                .field("distinctTrainingDays", Integer.toString(value.distinctTrainingDays()))
                .field("effectiveExercises", Integer.toString(value.effectiveExercises()))
                .field("effectiveVolumeKg", JsonText.number(value.effectiveVolumeKg()))
                .field("rpeSamples", Integer.toString(value.rpeSamples()))
                .field("averageRpe", JsonText.number(value.averageRpe()))
                .build();
    }

    private static String encodeMeasurements(List<AnalysisDataset.MeasurementInfo> values) {
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            AnalysisDataset.MeasurementInfo value = values.get(i);
            if (i > 0) json.append(',');
            json.append(JsonText.object()
                    .string("id", value.id())
                    .string("kind", value.kind())
                    .field("date", JsonText.quote(value.date().toString()))
                    .field("value", JsonText.number(value.value()))
                    .string("unit", value.unit())
                    .build());
        }
        return json.append(']').toString();
    }

    private static String encodeDiets(List<AnalysisDataset.DietInfo> values) {
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            AnalysisDataset.DietInfo value = values.get(i);
            if (i > 0) json.append(',');
            json.append(JsonText.object()
                    .string("id", value.id())
                    .field("date", JsonText.quote(value.date().toString()))
                    .string("meal", value.meal())
                    .string("name", value.name())
                    .string("provenance", value.provenance())
                    .field("calories", JsonText.number(value.calories()))
                    .field("proteinG", JsonText.number(value.proteinG()))
                    .field("carbsG", JsonText.number(value.carbsG()))
                    .field("fatG", JsonText.number(value.fatG()))
                    .build());
        }
        return json.append(']').toString();
    }

    private static void appendField(StringBuilder json, String name, String rawJson, boolean first) {
        if (!first) json.append(',');
        json.append(JsonText.quote(name)).append(':').append(rawJson);
    }

    private static AnalysisDataset.PlanInfo decodePlanInfo(Map<String, Object> map) {
        Integer versionNumber = map.get("versionNumber") == null ? null
                : requireInt(map, "versionNumber");
        return new AnalysisDataset.PlanInfo(requireString(map, "planUuid"),
                requireString(map, "planName"), requireString(map, "versionId"),
                versionNumber, requireString(map, "versionCreatedAt"));
    }

    private static List<AnalysisDataset.ExerciseInfo> decodeExercises(List<Object> values) {
        List<AnalysisDataset.ExerciseInfo> result = new ArrayList<>(values.size());
        for (int i = 0; i < values.size(); i++) {
            Map<String, Object> map = nestedObject(values.get(i), "exercises[" + i + "]", EXERCISE_FIELDS);
            result.add(new AnalysisDataset.ExerciseInfo(requireString(map, "id"),
                    requireString(map, "name"), requireString(map, "muscleGroup"),
                    requireString(map, "exerciseType"), requireString(map, "source"),
                    requireString(map, "catalogExerciseId")));
        }
        return result;
    }

    private static List<AnalysisDataset.SessionInfo> decodeSessions(List<Object> values) {
        List<AnalysisDataset.SessionInfo> result = new ArrayList<>(values.size());
        for (int i = 0; i < values.size(); i++) {
            Map<String, Object> map = nestedObject(values.get(i), "sessions[" + i + "]", SESSION_FIELDS);
            result.add(new AnalysisDataset.SessionInfo(requireString(map, "id"),
                    requireString(map, "clientId"), requireDate(map, "date"),
                    requireString(map, "title"), requireString(map, "status"),
                    requireInt(map, "revision"), requireString(map, "startedAt"),
                    requireString(map, "endedAt"), requireString(map, "zoneId"),
                    requireString(map, "source"),
                    map.containsKey("sourceWorkoutUuid")
                            ? requireString(map, "sourceWorkoutUuid") : "",
                    map.containsKey("sourcePrescriptionRevision")
                            ? requireInt(map, "sourcePrescriptionRevision") : 0));
        }
        return result;
    }

    private static List<AnalysisDataset.RecordInfo> decodeRecords(List<Object> values) {
        List<AnalysisDataset.RecordInfo> result = new ArrayList<>(values.size());
        for (int i = 0; i < values.size(); i++) {
            Map<String, Object> map = nestedObject(values.get(i), "records[" + i + "]", RECORD_FIELDS);
            result.add(new AnalysisDataset.RecordInfo(requireString(map, "id"),
                    requireString(map, "sessionId"), requireString(map, "exerciseId"),
                    requireNumber(map, "recordRpe", false), requireNumber(map, "velocity", false),
                    requireInt(map, "restSeconds")));
        }
        return result;
    }

    private static List<AnalysisDataset.SetInfo> decodeSets(List<Object> values) {
        List<AnalysisDataset.SetInfo> result = new ArrayList<>(values.size());
        for (int i = 0; i < values.size(); i++) {
            Map<String, Object> map = nestedObject(values.get(i), "sets[" + i + "]", SET_FIELDS);
            result.add(new AnalysisDataset.SetInfo(requireString(map, "id"),
                    requireString(map, "sessionId"), requireString(map, "recordId"),
                    requireString(map, "exerciseId"), requireString(map, "exerciseName"),
                    requireDate(map, "date"), requireInt(map, "setIndex"),
                    requireNumber(map, "weightKg", false), requireInt(map, "reps"),
                    requireBoolean(map, "warmup"), requireString(map, "state"),
                    requireNumber(map, "rawRpe", true), requireNumber(map, "effectiveRpe", true),
                    requireNumber(map, "rir", true), requireInt(map, "restSeconds"),
                    requireBoolean(map, "failed"), requireInt(map, "revision"),
                    requireNullableString(map, "completedAt"), requireBoolean(map, "effective"),
                    requireNumber(map, "volumeKg", false), requireString(map, "source")));
        }
        return result;
    }

    private static AnalysisDataset.Counts decodeCounts(Map<String, Object> map) {
        return new AnalysisDataset.Counts(requireInt(map, "totalSets"),
                requireInt(map, "effectiveWorkingSets"), requireInt(map, "warmupSets"),
                requireInt(map, "skippedSets"), requireInt(map, "pendingSets"),
                requireInt(map, "effectiveSessions"), requireInt(map, "distinctTrainingDays"),
                requireInt(map, "effectiveExercises"), requireNumber(map, "effectiveVolumeKg", false),
                requireInt(map, "rpeSamples"), requireNumber(map, "averageRpe", true));
    }

    private static List<AnalysisDataset.MeasurementInfo> decodeMeasurements(List<Object> values) {
        List<AnalysisDataset.MeasurementInfo> result = new ArrayList<>(values.size());
        for (int i = 0; i < values.size(); i++) {
            Map<String, Object> map = nestedObject(values.get(i), "measurements[" + i + "]",
                    MEASUREMENT_FIELDS);
            result.add(new AnalysisDataset.MeasurementInfo(requireString(map, "id"),
                    requireString(map, "kind"), requireDate(map, "date"),
                    requireNumber(map, "value", true), requireString(map, "unit")));
        }
        return result;
    }

    private static List<AnalysisDataset.DietInfo> decodeDiets(List<Object> values) {
        List<AnalysisDataset.DietInfo> result = new ArrayList<>(values.size());
        for (int i = 0; i < values.size(); i++) {
            Map<String, Object> map = nestedObject(values.get(i), "diets[" + i + "]", DIET_FIELDS);
            result.add(new AnalysisDataset.DietInfo(requireString(map, "id"),
                    requireDate(map, "date"), requireString(map, "meal"),
                    requireString(map, "name"), requireString(map, "provenance"),
                    requireNumber(map, "calories", false), requireNumber(map, "proteinG", false),
                    requireNumber(map, "carbsG", false), requireNumber(map, "fatG", false)));
        }
        return result;
    }

    private static Map<String, Object> nested(Map<String, Object> map, String key, String where,
                                              Set<String> required) {
        if (!map.containsKey(key)) {
            throw new StorageException("数据集载荷缺少必填字段：" + where + "." + key);
        }
        return nestedObject(map.get(key), where + "." + key, required);
    }

    private static Map<String, Object> nestedObject(Object value, String where, Set<String> required) {
        if (!(value instanceof Map<?, ?> raw)) {
            throw new StorageException("数据集载荷字段类型错误：" + where + " 必须是对象");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) raw;
        for (String key : required) {
            if (!map.containsKey(key)) {
                throw new StorageException("数据集载荷缺少必填字段：" + where + "." + key);
            }
        }
        return map;
    }

    private static List<Object> requireArray(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof List<?> raw)) {
            throw new StorageException("数据集载荷字段类型错误：" + key + " 必须是数组");
        }
        return new ArrayList<>(raw);
    }

    private static String requireString(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value == null) {
            return "";
        }
        if (!(value instanceof String text)) {
            throw new StorageException("数据集载荷字段类型错误：" + key + " 必须是字符串");
        }
        return text;
    }

    /** 可空字符串：JSON null 保持 null（如 completedAt 在库里可空，不能伪造成空串）。 */
    private static String requireNullableString(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value == null) {
            return null;
        }
        if (!(value instanceof String text)) {
            throw new StorageException("数据集载荷字段类型错误：" + key + " 必须是字符串");
        }
        return text;
    }

    private static int requireInt(Map<String, Object> map, String key) {
        double value = requireNumber(map, key, false);
        if (value != Math.rint(value) || value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new StorageException("数据集载荷字段不是整数：" + key);
        }
        return (int) value;
    }

    private static Double requireNumber(Map<String, Object> map, String key, boolean nullable) {
        Object value = map.get(key);
        if (value == null) {
            if (nullable) {
                return null;
            }
            throw new StorageException("数据集载荷缺少必填数值：" + key);
        }
        if (!(value instanceof Number number)) {
            throw new StorageException("数据集载荷字段类型错误：" + key + " 必须是数值");
        }
        double result = number.doubleValue();
        if (!Double.isFinite(result)) {
            throw new StorageException("数据集载荷字段不是有限数值：" + key);
        }
        return result;
    }

    private static boolean requireBoolean(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof Boolean result)) {
            throw new StorageException("数据集载荷字段类型错误：" + key + " 必须是布尔值");
        }
        return result;
    }

    private static LocalDate requireDate(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value == null) {
            throw new StorageException("数据集载荷缺少必填日期：" + key);
        }
        if (!(value instanceof String text) || text.isBlank()) {
            throw new StorageException("数据集载荷字段类型错误：" + key + " 必须是日期字符串");
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (RuntimeException e) {
            throw new StorageException("数据集载荷日期格式错误：" + key, e);
        }
    }

    private static Instant requireInstant(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof String text) || text.isBlank()) {
            throw new StorageException("数据集载荷字段类型错误：" + key + " 必须是时间字符串");
        }
        try {
            return Instant.parse(text.trim());
        } catch (RuntimeException e) {
            throw new StorageException("数据集载荷时间格式错误：" + key, e);
        }
    }
}
