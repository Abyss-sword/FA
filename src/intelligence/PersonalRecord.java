package intelligence;

/**
 * 单条个人纪录：指标信封 + 比较口径（comparisonBasis），sourceIds 指向达成该纪录的会话。
 */
public record PersonalRecord(String exerciseName, ExerciseMeta meta, PersonalRecordCategory category,
                             Metric metric, String comparisonBasis) {

    public PersonalRecord {
        if (exerciseName == null || exerciseName.isBlank()) {
            throw new IllegalArgumentException("动作名称不能为空");
        }
        exerciseName = exerciseName.trim();
        meta = meta == null ? new ExerciseMeta(TrackingType.CUSTOM, "", java.util.List.of(), java.util.List.of()) : meta;
        if (category == null) {
            throw new IllegalArgumentException("PR 类别不能为空");
        }
        if (metric == null) {
            throw new IllegalArgumentException("PR 指标不能为空");
        }
        comparisonBasis = comparisonBasis == null ? "" : comparisonBasis.trim();
    }
}
