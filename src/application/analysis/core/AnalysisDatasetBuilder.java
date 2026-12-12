package application.analysis.core;

import model.Exercise;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 从 TrainingPlan 生成统一分析数据集；不写任何业务表。
 *
 * <p>3.3 硬化（A 数据安全）：
 * <ul>
 *   <li>新增三参重载 {@link #from(TrainingPlan, Instant, AnalysisDatasetEnrichment)}，
 *       把计划版本/动作库 ID/身体测量/饮食纳入 dataset 与 datasetVersion；</li>
 *   <li>旧两参/一参签名委托空 enrichment，行为与 3.3-A 一致；</li>
 *   <li>缺失 uuid/client_id 的回退 ID 改为内容哈希（对会话/记录/组的遍历顺序不敏感），
 *       同一份数据重排后仍得到同一组 ID。</li>
 * </ul>
 */
public final class AnalysisDatasetBuilder {

    private static final int SHORT_HASH_CHARS = 32;

    private AnalysisDatasetBuilder() {
    }

    public static AnalysisDataset from(TrainingPlan plan) {
        return from(plan, Instant.now(), AnalysisDatasetEnrichment.empty());
    }

    public static AnalysisDataset from(TrainingPlan plan, Instant generatedAt) {
        return from(plan, generatedAt, AnalysisDatasetEnrichment.empty());
    }

    /** 带只读补充数据的构建入口（计划版本/动作库 ID/身体测量/饮食）。 */
    public static AnalysisDataset from(TrainingPlan plan, Instant generatedAt,
                                       AnalysisDatasetEnrichment enrichment) {
        AnalysisDatasetEnrichment extra = enrichment == null ? AnalysisDatasetEnrichment.empty()
                : enrichment;
        if (plan == null) {
            return empty(null, generatedAt);
        }
        List<AnalysisDataset.ExerciseInfo> exercises = new ArrayList<>();
        for (Exercise exercise : plan.getExercises()) {
            exercises.add(new AnalysisDataset.ExerciseInfo(exerciseId(exercise), exercise.getName(),
                    exercise.getMuscleGroup() == null ? "UNKNOWN" : exercise.getMuscleGroup().name(),
                    exercise.getExerciseType() == null ? "UNKNOWN" : exercise.getExerciseType().name(),
                    AnalysisRules.SOURCE_LOCAL, extra.catalogIdFor(exercise)));
        }
        List<AnalysisDataset.SessionInfo> sessions = new ArrayList<>();
        List<AnalysisDataset.RecordInfo> records = new ArrayList<>();
        List<AnalysisDataset.SetInfo> sets = new ArrayList<>();
        Map<String, Integer> sessionKeys = new LinkedHashMap<>();
        Map<String, Integer> recordKeys = new LinkedHashMap<>();
        Map<String, Integer> setKeys = new LinkedHashMap<>();
        for (TrainingSession session : plan.getSessions()) {
            if (session == null || session.getDate() == null) {
                continue;
            }
            String sessionId = stableSessionId(session, sessionKeys);
            sessions.add(new AnalysisDataset.SessionInfo(sessionId, session.getClientId(), session.getDate(),
                    session.getTitle(), session.getStatus(), session.getRevision(),
                    session.getLocalStartedAt(), session.getEndedAt(), session.getZoneId(),
                    AnalysisRules.SOURCE_LOCAL, session.getSourceWorkoutUuid(),
                    session.getSourcePrescriptionRevision()));
            for (TrainingRecord record : session.getRecords()) {
                if (record == null || record.getExercise() == null) {
                    continue;
                }
                String exerciseId = exerciseId(record.getExercise());
                String recordId = stableRecordId(sessionId, record, recordKeys);
                records.add(new AnalysisDataset.RecordInfo(recordId, sessionId, exerciseId,
                        record.getRpe(), record.getVelocity(), record.getRestSeconds()));
                int setIndex = 0;
                for (TrainingSet set : record.getSets()) {
                    if (set == null) {
                        continue;
                    }
                    setIndex++;
                    String setId = stableSetId(sessionId, recordId, set, setKeys);
                    boolean effective = AnalysisRules.isEffective(session, set);
                    Double effectiveRpe = AnalysisRules.effectiveRpe(set, record);
                    sets.add(new AnalysisDataset.SetInfo(setId, sessionId, recordId, exerciseId,
                            record.getExercise().getName(), session.getDate(), setIndex,
                            set.getWeight(), set.getReps(), set.isWarmup(), set.getState(),
                            set.getRpe(), effectiveRpe, set.getRir(), set.getRestSeconds(),
                            set.isFailed(), set.getRevision(), set.getCompletedAt(), effective,
                            AnalysisRules.volume(set), AnalysisRules.SOURCE_LOCAL));
                }
            }
        }
        DatasetStats stats = DatasetStats.of(sets, sessions);
        AnalysisDataset.PlanInfo planInfo = planInfo(plan, extra);
        String version = version(plan, planInfo, exercises, sessions, records, sets,
                extra.measurements(), extra.diets());
        return new AnalysisDataset(version, plan.getName(), plan.getUuid(), generatedAt,
                exercises, sessions, records, sets, stats.counts(),
                stats.firstDate(), stats.lastDate(), stats.historyDays(), planInfo,
                extra.measurements(), extra.diets());
    }

    private static AnalysisDataset empty(String planName, Instant generatedAt) {
        return new AnalysisDataset("empty", planName, "", generatedAt, List.of(), List.of(), List.of(),
                List.of(), new AnalysisDataset.Counts(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, null),
                null, null, 0, AnalysisDataset.PlanInfo.empty(), List.of(), List.of());
    }

    /** 计划身份永远取 TrainingPlan 本身；版本字段来自 enrichment，避免快照里出现“别人的计划”。 */
    private static AnalysisDataset.PlanInfo planInfo(TrainingPlan plan,
                                                     AnalysisDatasetEnrichment enrichment) {
        AnalysisDataset.PlanInfo source = enrichment.planInfo();
        return new AnalysisDataset.PlanInfo(nvl(plan.getUuid()), plan.getName(),
                source.versionId(), source.versionNumber(), source.versionCreatedAt());
    }

    private static String exerciseId(Exercise exercise) {
        return "exercise:" + exercise.getName() + ":" + exercise.getMuscleGroup() + ":"
                + exercise.getExerciseType();
    }

    private static String stableSessionId(TrainingSession session, Map<String, Integer> keys) {
        if (session.getUuid() != null && !session.getUuid().isBlank()) {
            return session.getUuid().trim();
        }
        if (session.getClientId() != null && !session.getClientId().isBlank()) {
            return session.getClientId().trim();
        }
        String key = nvl(session.getDate() == null ? null : session.getDate().toString())
                + "|" + sessionContent(session);
        int duplicate = keys.merge(key, 1, Integer::sum);
        return "session:" + nvl(session.getDate() == null ? null : session.getDate().toString())
                + ":" + shortHash(key) + (duplicate > 1 ? ":" + duplicate : "");
    }

    private static String stableRecordId(String sessionId, TrainingRecord record,
                                         Map<String, Integer> keys) {
        if (record.getUuid() != null && !record.getUuid().isBlank()) {
            return record.getUuid().trim();
        }
        String key = sessionId + "|" + recordContent(record);
        int duplicate = keys.merge(key, 1, Integer::sum);
        return "record:" + shortHash(key) + (duplicate > 1 ? ":" + duplicate : "");
    }

    private static String stableSetId(String sessionId, String recordId, TrainingSet set,
                                      Map<String, Integer> keys) {
        if (set.getUuid() != null && !set.getUuid().isBlank()) {
            return set.getUuid().trim();
        }
        if (set.getClientId() != null && !set.getClientId().isBlank()) {
            return set.getClientId().trim();
        }
        String key = sessionId + "|" + recordId + "|" + setContent(set);
        int duplicate = keys.merge(key, 1, Integer::sum);
        return "set:" + shortHash(key) + (duplicate > 1 ? ":" + duplicate : "");
    }

    /** 会话内容签名：组/记录按内容排序，重排不改变签名。 */
    private static String sessionContent(TrainingSession session) {
        StringBuilder value = new StringBuilder();
        value.append(nvl(session.getTitle())).append('|')
                .append(nvl(session.getStatus())).append('|')
                .append(session.getRevision()).append('|')
                .append(nvl(session.getLocalStartedAt())).append('|')
                .append(nvl(session.getEndedAt())).append('|')
                .append(nvl(session.getZoneId())).append('|');
        List<String> recordContents = new ArrayList<>();
        for (TrainingRecord record : session.getRecords()) {
            if (record != null && record.getExercise() != null) {
                recordContents.add(recordContent(record));
            }
        }
        recordContents.sort(String::compareTo);
        for (String content : recordContents) {
            value.append(content).append(';');
        }
        return value.toString();
    }

    /** 记录内容签名：动作 + 记录字段 + 组内容（组按内容排序，重排不改变签名）。 */
    private static String recordContent(TrainingRecord record) {
        StringBuilder value = new StringBuilder();
        value.append(record.getExercise() == null ? "" : exerciseId(record.getExercise()))
                .append('|').append(record.getRpe()).append('|').append(record.getVelocity())
                .append('|').append(record.getRestSeconds()).append('|');
        List<String> setContents = new ArrayList<>();
        for (TrainingSet set : record.getSets()) {
            if (set != null) {
                setContents.add(setContent(set));
            }
        }
        setContents.sort(String::compareTo);
        for (String content : setContents) {
            value.append(content).append(';');
        }
        return value.toString();
    }

    private static String setContent(TrainingSet set) {
        return set.getWeight() + "|" + set.getReps() + "|" + set.isWarmup() + "|"
                + nvl(set.getState()) + "|" + set.getRpe() + "|" + set.getRir() + "|"
                + set.getRestSeconds() + "|" + set.isFailed() + "|" + set.getRevision() + "|"
                + nvl(set.getCompletedAt());
    }

    private static String shortHash(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            String hex = HexFormat.of().formatHex(bytes);
            return hex.length() > SHORT_HASH_CHARS ? hex.substring(0, SHORT_HASH_CHARS) : hex;
        } catch (Exception e) {
            return Integer.toHexString(value.hashCode());
        }
    }

    private static String nvl(String value) {
        return value == null ? "" : value;
    }

    /** datasetVersion 覆盖计划身份/版本、动作库 ID、会话/记录/组字段、身体测量与饮食。 */
    private static String version(TrainingPlan plan, AnalysisDataset.PlanInfo planInfo,
                                  List<AnalysisDataset.ExerciseInfo> exercises,
                                  List<AnalysisDataset.SessionInfo> sessions,
                                  List<AnalysisDataset.RecordInfo> records,
                                  List<AnalysisDataset.SetInfo> sets,
                                  List<AnalysisDataset.MeasurementInfo> measurements,
                                  List<AnalysisDataset.DietInfo> diets) {
        StringBuilder value = new StringBuilder();
        value.append(plan.getName()).append('|').append(plan.getUuid()).append('|')
                .append(planInfo.versionId()).append(',').append(planInfo.versionNumber()).append(',')
                .append(planInfo.versionCreatedAt()).append(';');
        for (AnalysisDataset.ExerciseInfo exercise : exercises) {
            value.append(exercise.id()).append(',').append(exercise.name()).append(',')
                    .append(exercise.muscleGroup()).append(',').append(exercise.exerciseType())
                    .append(',').append(exercise.source()).append(',').append(exercise.catalogExerciseId())
                    .append(';');
        }
        for (AnalysisDataset.SessionInfo session : sessions) {
            value.append(session.id()).append(',').append(session.clientId()).append(',')
                    .append(session.date()).append(',').append(session.title()).append(',')
                    .append(session.status()).append(',').append(session.revision()).append(',')
                    .append(session.startedAt()).append(',').append(session.endedAt()).append(',')
                    .append(session.zoneId()).append(',').append(session.source()).append(';');
        }
        for (AnalysisDataset.RecordInfo record : records) {
            value.append(record.id()).append(',').append(record.sessionId()).append(',')
                    .append(record.exerciseId()).append(',').append(record.recordRpe()).append(',')
                    .append(record.velocity()).append(',').append(record.restSeconds()).append(';');
        }
        for (AnalysisDataset.SetInfo set : sets) {
            value.append(set.id()).append(',').append(set.sessionId()).append(',')
                    .append(set.recordId()).append(',').append(set.exerciseId()).append(',')
                    .append(set.exerciseName()).append(',').append(set.date()).append(',')
                    .append(set.setIndex()).append(',').append(set.weightKg()).append(',')
                    .append(set.reps()).append(',').append(set.warmup()).append(',')
                    .append(set.state()).append(',').append(set.rawRpe()).append(',')
                    .append(set.effectiveRpe()).append(',').append(set.rir()).append(',')
                    .append(set.restSeconds()).append(',').append(set.failed()).append(',')
                    .append(set.revision()).append(',').append(set.completedAt()).append(',')
                    .append(set.effective()).append(',').append(set.volumeKg()).append(',')
                    .append(set.source()).append(';');
        }
        for (AnalysisDataset.MeasurementInfo measurement : measurements) {
            value.append(measurement.id()).append(',').append(measurement.kind()).append(',')
                    .append(measurement.date()).append(',').append(measurement.value()).append(',')
                    .append(measurement.unit()).append(';');
        }
        for (AnalysisDataset.DietInfo diet : diets) {
            value.append(diet.id()).append(',').append(diet.date()).append(',').append(diet.meal())
                    .append(',').append(diet.name()).append(',').append(diet.provenance()).append(',')
                    .append(diet.calories()).append(',').append(diet.proteinG()).append(',')
                    .append(diet.carbsG()).append(',').append(diet.fatG()).append(';');
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return Integer.toHexString(value.toString().hashCode());
        }
    }
}
