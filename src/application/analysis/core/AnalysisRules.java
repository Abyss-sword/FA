package application.analysis.core;

import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;

/** 3.3-A 统一分析口径：有效工作组、热身/跳过/未完成与缺失 RPE 的唯一判定。 */
public final class AnalysisRules {

    public static final String RULE_VERSION = "3.3-A";
    public static final String SOURCE_LOCAL = "LOCAL_SQLITE";

    private AnalysisRules() {
    }

    /** 会话完成才可能产生有效组；旧数据 status 为空按完成处理。 */
    public static boolean isCompletedSession(TrainingSession session) {
        return session != null && (session.getStatus() == null
                || TrainingSession.STATUS_COMPLETED.equals(session.getStatus()));
    }

    /** 有效工作组：组已完成、非热身，且所属会话已完成。 */
    public static boolean isEffective(TrainingSession session, TrainingSet set) {
        return set != null && isCompletedSession(session)
                && TrainingSet.STATE_COMPLETED.equals(set.getState())
                && !set.isWarmup();
    }

    public static boolean isWarmup(TrainingSet set) {
        return set != null && set.isWarmup();
    }

    public static boolean isSkipped(TrainingSet set) {
        return set != null && TrainingSet.STATE_SKIPPED.equals(set.getState());
    }

    /** 未完成：既非完成也非跳过（PLANNED/旧空状态）。 */
    public static boolean isPending(TrainingSet set) {
        return set != null && !isSkipped(set)
                && !TrainingSet.STATE_COMPLETED.equals(set.getState());
    }

    /** RPE 只取 1..10；0/null/越界一律视为未知。 */
    public static Double validRpe(Double raw) {
        return raw != null && raw > 0 && raw <= 10 ? raw : null;
    }

    /** 组 RPE 优先；缺失时回退到动作记录 RPE；仍未知返回 null，绝不按 0。 */
    public static Double effectiveRpe(TrainingSet set, TrainingRecord record) {
        Double value = validRpe(set == null ? null : set.getRpe());
        if (value == null && record != null) {
            value = validRpe(record.getRpe());
        }
        return value;
    }

    /** 训练量只对有效组计算；重量或次数无效返回 0（仍保留组存在性）。 */
    public static double volume(TrainingSet set) {
        if (set == null || set.getWeight() < 0 || set.getReps() <= 0) {
            return 0;
        }
        return set.getWeight() * set.getReps();
    }
}
