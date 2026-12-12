package intelligence.nutrition;

/**
 * 用户自报活动水平：与 Mifflin-St Jeor 基础能量消耗相乘得到估计维持热量。
 *
 * <p>活动系数是公开的工程近似值；用户未提供时不得猜测，冷启动退回体重×30 并标注。</p>
 */
public enum ActivityLevel {
    /** 久坐，几乎不运动。 */
    SEDENTARY(1.2),
    /** 轻度活动，每周 1–3 次轻量运动。 */
    LIGHT(1.375),
    /** 中度活动，每周 3–5 次运动。 */
    MODERATE(1.55),
    /** 高度活动，每周 6–7 次运动。 */
    HIGH(1.725),
    /** 极高活动，体力劳动或每天两练。 */
    VERY_HIGH(1.9);

    private final double factor;

    ActivityLevel(double factor) {
        this.factor = factor;
    }

    /** 活动系数（乘在基础能量消耗上）。 */
    public double factor() {
        return factor;
    }
}
