package application.analysis.core;

import model.Exercise;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import model.TrainingPlan;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 短 TTL 数据集缓存：按计划内容签名缓存，避免同一查询窗口反复全量构建。
 *
 * <p>签名覆盖全部会影响指标的输入：计划身份与 plan_version、动作库稳定 ID、
 * 会话/记录/组字段、身体测量与饮食；内容变化会生成新签名。
 * 缺失 revision 的自定义计划由调用方显式 invalidate。持久化快照见 storage 层。</p>
 */
public final class AnalysisDatasetCache {

    private static final long DEFAULT_TTL_MS = 30_000L;
    private static final int DEFAULT_MAX_ENTRIES = 16;

    private final long ttlMs;
    private final int maxEntries;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    public AnalysisDatasetCache() {
        this(DEFAULT_TTL_MS, DEFAULT_MAX_ENTRIES);
    }

    public AnalysisDatasetCache(long ttlMs, int maxEntries) {
        this.ttlMs = Math.max(1_000L, ttlMs);
        this.maxEntries = Math.max(1, maxEntries);
    }

    public AnalysisDataset get(String signature) {
        if (signature == null) return null;
        Entry entry = entries.get(signature);
        if (entry == null) return null;
        if (System.currentTimeMillis() - entry.createdAt > ttlMs) {
            entries.remove(signature);
            return null;
        }
        return entry.dataset;
    }

    public void put(String signature, AnalysisDataset dataset) {
        if (signature == null || dataset == null) return;
        entries.put(signature, new Entry(dataset, System.currentTimeMillis()));
        if (entries.size() > maxEntries) {
            Iterator<String> keys = entries.keySet().iterator();
            while (entries.size() > maxEntries && keys.hasNext()) {
                String key = keys.next();
                if (!key.equals(signature)) entries.remove(key);
            }
        }
    }

    public void invalidateAll() {
        entries.clear();
    }

    public int size() {
        return entries.size();
    }

    /** 计划内容签名（无补充数据）；委托 empty enrichment，保持旧行为。 */
    public static String signature(TrainingPlan plan) {
        return signature(plan, AnalysisDatasetEnrichment.empty());
    }

    /** 计划 + 只读补充数据的完整内容签名；不构造完整数据集，但会扫描会话/记录/组。 */
    public static String signature(TrainingPlan plan, AnalysisDatasetEnrichment enrichment) {
        if (plan == null) return "null";
        AnalysisDatasetEnrichment extra = enrichment == null ? AnalysisDatasetEnrichment.empty()
                : enrichment;
        AnalysisDataset.PlanInfo planInfo = extra.planInfo();
        StringBuilder value = new StringBuilder();
        value.append(plan.getName()).append('|').append(plan.getUuid()).append('|')
                .append(planInfo.versionId()).append('|').append(planInfo.versionNumber()).append('|')
                .append(planInfo.versionCreatedAt()).append('|')
                .append(plan.getExercises().size()).append('|');
        for (Exercise exercise : plan.getExercises()) {
            value.append(exercise.getName()).append(',').append(exercise.getMuscleGroup()).append(',')
                    .append(exercise.getExerciseType()).append(',')
                    .append(extra.catalogIdFor(exercise)).append(';');
        }
        for (TrainingSession session : plan.getSessions()) {
            if (session == null) continue;
            value.append(session.getUuid()).append(',').append(session.getClientId()).append(',')
                    .append(session.getDate()).append(',').append(session.getTitle()).append(',')
                    .append(session.getStatus()).append(',').append(session.getRevision()).append(',')
                    .append(session.getLocalStartedAt()).append(',').append(session.getEndedAt())
                    .append(',').append(session.getZoneId()).append(';');
            for (TrainingRecord record : session.getRecords()) {
                if (record == null) continue;
                value.append(record.getUuid()).append(',')
                        .append(record.getExercise() == null ? "" : record.getExercise().getName())
                        .append(',')
                        .append(record.getExercise() == null ? "" : record.getExercise().getMuscleGroup())
                        .append(',')
                        .append(record.getExercise() == null ? "" : record.getExercise().getExerciseType())
                        .append(',').append(record.getRpe()).append(',').append(record.getVelocity())
                        .append(',').append(record.getRestSeconds()).append(';');
                for (TrainingSet set : record.getSets()) {
                    if (set == null) continue;
                    value.append(set.getUuid()).append(',').append(set.getClientId()).append(',')
                            .append(set.getState()).append(',').append(set.isWarmup()).append(',')
                            .append(set.getWeight()).append(',').append(set.getReps()).append(',')
                            .append(set.getRpe()).append(',').append(set.getRir()).append(',')
                            .append(set.getRestSeconds()).append(',').append(set.isFailed()).append(',')
                            .append(set.getRevision()).append(',').append(set.getCompletedAt())
                            .append(';');
                }
            }
        }
        for (AnalysisDataset.MeasurementInfo measurement : extra.measurements()) {
            value.append("m:").append(measurement.id()).append(',').append(measurement.kind())
                    .append(',').append(measurement.date()).append(',').append(measurement.value())
                    .append(',').append(measurement.unit()).append(';');
        }
        for (AnalysisDataset.DietInfo diet : extra.diets()) {
            value.append("d:").append(diet.id()).append(',').append(diet.date()).append(',')
                    .append(diet.meal()).append(',').append(diet.name()).append(',')
                    .append(diet.provenance()).append(',').append(diet.calories()).append(',')
                    .append(diet.proteinG()).append(',').append(diet.carbsG()).append(',')
                    .append(diet.fatG()).append(';');
        }
        return value.toString();
    }

    private record Entry(AnalysisDataset dataset, long createdAt) {
    }
}
