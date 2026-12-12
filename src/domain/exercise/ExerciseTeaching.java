package domain.exercise;

/**
 * 教学映射记录：指向 {@code service.ExerciseGuideLibrary} 的既有要领键，或明确标记 TODO。
 *
 * <p>不复制教学正文；未收录且无可复用模式时 matchType=TODO、guideKey=null，
 * 由 UI/报告显式提示待补，而不是伪造一段“教学”。</p>
 */
public record ExerciseTeaching(String exerciseId, String guideKey, GuideMatchType matchType,
                               String source, String note) {

    public ExerciseTeaching {
        if (exerciseId == null || exerciseId.isBlank()) {
            throw new IllegalArgumentException("exerciseId 不能为空");
        }
        matchType = matchType == null ? GuideMatchType.TODO : matchType;
        if (matchType == GuideMatchType.TODO) {
            guideKey = null;
        } else if (guideKey == null || guideKey.isBlank()) {
            throw new IllegalArgumentException("已映射教学必须有 guideKey");
        }
        source = source == null || source.isBlank() ? "ExerciseGuideLibrary" : source;
        note = note == null || note.isBlank() ? null : note;
    }

    /** 是否有可直接展示的既有教学文本。 */
    public boolean hasGuide() {
        return matchType != GuideMatchType.TODO && guideKey != null;
    }
}
