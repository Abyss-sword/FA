package service;

import model.DietEntry;

/**
 * 份量换算结果（纯逻辑，不依赖 UI / 数据库 / JavaFX）。
 *
 * <p>支持两种营养录入口径：
 * <ul>
 *   <li>{@link #fromPer100}：按每 100g 营养值 × 份量比例换算实际摄入；</li>
 *   <li>{@link #total}：营养值直接是整份合计（旧模式，对应 {@link DietEntry#BASIS_TOTAL}）。</li>
 * </ul>
 *
 * <p><b>缺失不当 0：</b>宏量营养传入 null 表示“未知”。结果里对应数值写 0 只是占位，
 * 同时 {@link #completeness()} 标为 {@link DietEntry#PARTIAL}，调用方不得把占位 0
 * 当作真实摄入统计。热量是必需输入（缺失时不该生成记录，由调用方校验）。
 *
 * @param calories     热量（kcal）
 * @param protein      蛋白质（g）
 * @param carbs        碳水（g）
 * @param fat          脂肪（g）
 * @param completeness 完整度：{@link DietEntry#COMPLETE} 或 {@link DietEntry#PARTIAL}
 */
public record NutritionPortion(double calories, double protein, double carbs, double fat,
                               String completeness) {

    /**
     * 按每 100g 营养值换算指定份量（g）：所有数值等比缩放 {@code grams / 100}。
     *
     * @param kcalPer100    每 100g 热量（kcal），必须非负
     * @param proteinPer100 每 100g 蛋白质（g），null 表示未知
     * @param carbsPer100   每 100g 碳水（g），null 表示未知
     * @param fatPer100     每 100g 脂肪（g），null 表示未知
     * @param grams         实际份量（g），必须大于 0
     * @return 换算后的营养值与完整度
     * @throws IllegalArgumentException 份量为 0 或负数
     */
    public static NutritionPortion fromPer100(double kcalPer100, Double proteinPer100,
                                              Double carbsPer100, Double fatPer100,
                                              double grams) {
        if (grams <= 0) {
            throw new IllegalArgumentException("份量必须大于 0g，当前为 " + grams + "g");
        }
        if (kcalPer100 < 0) {
            throw new IllegalArgumentException("热量不能为负数，当前为 " + kcalPer100);
        }
        double factor = grams / 100.0;
        boolean missing = proteinPer100 == null || carbsPer100 == null || fatPer100 == null;
        return new NutritionPortion(
                kcalPer100 * factor,
                scale(proteinPer100, factor),
                scale(carbsPer100, factor),
                scale(fatPer100, factor),
                missing ? DietEntry.PARTIAL : DietEntry.COMPLETE);
    }

    /**
     * 旧模式：直接给出整份合计营养值（对应 {@link DietEntry#BASIS_TOTAL}）。
     *
     * @param calories 整份热量（kcal）
     * @param protein  整份蛋白质（g），null 表示未知
     * @param carbs    整份碳水（g），null 表示未知
     * @param fat      整份脂肪（g），null 表示未知
     * @return 营养值与完整度
     */
    public static NutritionPortion total(double calories, Double protein, Double carbs, Double fat) {
        boolean missing = protein == null || carbs == null || fat == null;
        return new NutritionPortion(
                calories,
                protein == null ? 0 : protein,
                carbs == null ? 0 : carbs,
                fat == null ? 0 : fat,
                missing ? DietEntry.PARTIAL : DietEntry.COMPLETE);
    }

    /** 是否含缺失营养（缺失项在结果里只是占位 0）。 */
    public boolean partial() {
        return DietEntry.PARTIAL.equals(completeness);
    }

    private static double scale(Double per100, double factor) {
        return per100 == null ? 0 : per100 * factor;
    }
}
