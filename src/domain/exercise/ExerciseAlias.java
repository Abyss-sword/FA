package domain.exercise;

/**
 * 动作别名（用于历史名称/双语/常用简称的解析）。
 *
 * <p>{@code normalized} 为去空白/标点/全半角归一后的匹配键；同一动作内唯一。
 * 未知置信度保持 null（例如内置目录别名无需概率）。</p>
 */
public record ExerciseAlias(String exerciseId, String alias, String normalized,
                            AliasSource source, Double confidence) {

    public ExerciseAlias {
        if (exerciseId == null || exerciseId.isBlank()) {
            throw new IllegalArgumentException("exerciseId 不能为空");
        }
        if (alias == null || alias.isBlank()) {
            throw new IllegalArgumentException("alias 不能为空");
        }
        alias = alias.trim();
        String key = normalized == null || normalized.isBlank()
                ? ExerciseIds.matchKey(alias) : normalized.trim();
        if (key.isBlank()) {
            throw new IllegalArgumentException("别名归一化后为空：" + alias);
        }
        normalized = key;
        source = source == null ? AliasSource.CATALOG : source;
    }
}
