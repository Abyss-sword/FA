package intelligence.nutrition;

/**
 * 体重平滑方法（版本化）：7 日中位数/均值，或按日间隔折算的 EMA。
 *
 * <p>缺失日不插值、不插零；EMA 只在实际记录日更新，并按距上次记录的间隔折算衰减。</p>
 */
public enum WeightSmoothing {
    /** 7 日滑动中位数（默认，对单日水分波动更稳健）。 */
    MEDIAN_7D(WeightSmoother.METHOD_MEDIAN),
    /** 7 日滑动均值。 */
    MEAN_7D(WeightSmoother.METHOD_MEAN),
    /** 按日间隔折算的 EMA（版本 {@link NutritionAlgorithmVersion#EMA_VERSION}）。 */
    EMA_7D(WeightSmoother.METHOD_EMA);

    private final String methodCode;

    WeightSmoothing(String methodCode) {
        this.methodCode = methodCode;
    }

    /** 写入输出、用于审计的方法标识。 */
    public String methodCode() {
        return methodCode;
    }
}
