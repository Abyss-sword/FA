package application.analysis;

/**
 * 分析算法选项（版本化、可配置、可禁用启发式）。
 *
 * <p>默认值即规范口径：等效组 alpha=0.5 仅作启发式敏感性分析，可禁用；
 * 体重平滑 7 日窗口、至少 4 个有效样本才出趋势；力量视图最多展示 50 个动作序列
 * （避免未过滤时动作过多拖慢 UI，可用动作/肌群过滤缩小）。</p>
 *
 * @param equivalentSetAlpha   等效组 alpha（直接组 + alpha × 间接组）
 * @param equivalentSetsEnabled 是否启用等效组（禁用时等效组=直接组并标注）
 * @param maxStrengthExercises 力量视图最多返回的动作序列数（>=1）
 * @param trendWindowDays      平滑趋势窗口天数（默认 7）
 * @param trendMinSamples      输出趋势点所需的最少有效样本数（默认 4）
 */
public record AnalysisOptions(double equivalentSetAlpha, boolean equivalentSetsEnabled,
                              int maxStrengthExercises, int trendWindowDays, int trendMinSamples) {

    public AnalysisOptions {
        if (!Double.isFinite(equivalentSetAlpha) || equivalentSetAlpha < 0 || equivalentSetAlpha > 1) {
            throw new IllegalArgumentException("等效组 alpha 必须在 0–1 之间：" + equivalentSetAlpha);
        }
        if (maxStrengthExercises < 1 || maxStrengthExercises > 500) {
            throw new IllegalArgumentException("力量视图动作上限必须在 1–500 之间：" + maxStrengthExercises);
        }
        if (trendWindowDays < 2 || trendWindowDays > 90) {
            throw new IllegalArgumentException("趋势窗口天数必须在 2–90 之间：" + trendWindowDays);
        }
        if (trendMinSamples < 2 || trendMinSamples > trendWindowDays) {
            throw new IllegalArgumentException("趋势最少样本数必须在 2–窗口天数 之间：" + trendMinSamples);
        }
    }

    /** 规范默认值。 */
    public static AnalysisOptions defaults() {
        return new AnalysisOptions(0.5, true, 50, 7, 4);
    }

    public AnalysisOptions withEquivalentSetAlpha(double alpha) {
        return new AnalysisOptions(alpha, equivalentSetsEnabled, maxStrengthExercises,
                trendWindowDays, trendMinSamples);
    }

    public AnalysisOptions withEquivalentSetsEnabled(boolean enabled) {
        return new AnalysisOptions(equivalentSetAlpha, enabled, maxStrengthExercises,
                trendWindowDays, trendMinSamples);
    }

    public AnalysisOptions withMaxStrengthExercises(int max) {
        return new AnalysisOptions(equivalentSetAlpha, equivalentSetsEnabled, max,
                trendWindowDays, trendMinSamples);
    }

    public AnalysisOptions withTrendWindow(int windowDays, int minSamples) {
        return new AnalysisOptions(equivalentSetAlpha, equivalentSetsEnabled, maxStrengthExercises,
                windowDays, minSamples);
    }

    /** 缓存键（选项参与缓存，选项变化需重算）。 */
    public String cacheKey() {
        return "alpha=" + equivalentSetAlpha + ";eq=" + equivalentSetsEnabled
                + ";maxEx=" + maxStrengthExercises + ";tw=" + trendWindowDays
                + ";tn=" + trendMinSamples;
    }
}
