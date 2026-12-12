package model;

import java.time.LocalDate;

/**
 * 饮食记录条目（单条食物摄入，带餐次）。
 *
 * <p>M1-10（NU-01）起补充营养口径字段，用于“份量换算 / 部分营养缺失 / 来源追踪”：
 * <ul>
 *   <li>{@link #basis()}：营养值口径，{@link #BASIS_PER_100G} 表示按每 100g 记录，
 *       {@link #BASIS_TOTAL} 表示数值是整份合计（旧模式）；旧数据为 null。</li>
 *   <li>{@link #portionGrams()}：份量（g），仅在 PER_100G 口径下有意义；旧数据为 null。</li>
 *   <li>{@link #completeness()}：营养完整度，见 {@link #COMPLETE}/{@link #PARTIAL}/{@link #ESTIMATE}；
 *       旧数据为 null。</li>
 *   <li>{@link #provenance()}：来源，见 PROVENANCE_* 常量；旧数据为 null。</li>
 * </ul>
 *
 * <p><b>缺失不当 0：</b>{@link #PARTIAL} 表示部分宏量营养未填写，此时对应的数值只是占位 0，
 * 统计与展示必须按“缺失”处理，不能当作真实摄入 0。</p>
 *
 * @param id           数据库主键，未入库时为 0
 * @param date         记录日期
 * @param meal         餐次（历史数据可能是 breakfast/lunch/dinner/snack，也可能是本地化名称）
 * @param name         食物名称
 * @param calories     热量（kcal）；PER_100G 时为每 100g 热量，否则为整份合计
 * @param protein      蛋白质（g）
 * @param carbs        碳水（g）
 * @param fat          脂肪（g）
 * @param basis        营养口径，可空
 * @param portionGrams 份量（g），可空
 * @param completeness 完整度，可空
 * @param provenance   数据来源，可空
 */
public record DietEntry(long id, LocalDate date, String meal, String name,
                        double calories, double protein, double carbs, double fat,
                        String basis, Double portionGrams, String completeness, String provenance) {

    /** 完整度：四项营养值齐全，且由用户确认（或来自饮食安排）。 */
    public static final String COMPLETE = "COMPLETE";
    /** 完整度：部分宏量营养缺失；缺失项按 0 占位，不代表真实为 0。 */
    public static final String PARTIAL = "PARTIAL";
    /** 完整度：估算值（AI/粗估），需要用户确认后才能当作事实。 */
    public static final String ESTIMATE = "ESTIMATE";

    /** 口径：营养值按每 100g 食物记录，配合 {@link #portionGrams()} 换算实际份量。 */
    public static final String BASIS_PER_100G = "PER_100G";
    /** 口径：营养值就是整份合计（旧模式，无份量概念）。 */
    public static final String BASIS_TOTAL = "TOTAL";

    /** 来源：用户在当前界面手动录入。 */
    public static final String PROVENANCE_MANUAL = "MANUAL";
    /** 来源：点击常吃食物快捷填充。 */
    public static final String PROVENANCE_FAVORITE = "FAVORITE";
    /** 来源：点击最近记录（chips）快捷填充。 */
    public static final String PROVENANCE_RECENT = "RECENT";
    /** 来源：饮食安排“记录为已吃”。 */
    public static final String PROVENANCE_PLAN = "PLAN";
    /** 来源：AI/图片估餐（粗估）。 */
    public static final String PROVENANCE_AI_ESTIMATE = "AI_ESTIMATE";
    /** 来源：复制昨日或整餐。 */
    public static final String PROVENANCE_COPY = "COPY";

    /** 兼容旧调用：未指定餐次，营养口径字段全部为 null（旧数据语义）。 */
    public DietEntry(long id, LocalDate date, String name,
                     double calories, double protein, double carbs, double fat) {
        this(id, date, "", name, calories, protein, carbs, fat, null, null, null, null);
    }

    /** 兼容旧调用：带餐次，营养口径字段全部为 null（旧数据语义）。 */
    public DietEntry(long id, LocalDate date, String meal, String name,
                     double calories, double protein, double carbs, double fat) {
        this(id, date, meal, name, calories, protein, carbs, fat, null, null, null, null);
    }

    /** 新建（尚未入库）条目，未指定餐次。 */
    public static DietEntry newEntry(LocalDate date, String name,
                                     double calories, double protein, double carbs, double fat) {
        return new DietEntry(0, date, "", name, calories, protein, carbs, fat);
    }

    /** 新建（尚未入库）条目，带餐次。 */
    public static DietEntry newEntry(LocalDate date, String meal, String name,
                                     double calories, double protein, double carbs, double fat) {
        return new DietEntry(0, date, meal == null ? "" : meal.trim(),
                name, calories, protein, carbs, fat);
    }

    /** 新建（尚未入库）条目，带完整营养口径（份量/完整度/来源）。 */
    public static DietEntry newEntry(LocalDate date, String meal, String name,
                                     double calories, double protein, double carbs, double fat,
                                     String basis, Double portionGrams,
                                     String completeness, String provenance) {
        return new DietEntry(0, date, meal == null ? "" : meal.trim(), name,
                calories, protein, carbs, fat, basis, portionGrams, completeness, provenance);
    }

    /**
     * 复制为另一天的新条目（id 置 0，等待入库）。
     *
     * <p>营养快照（含 missing 标记、口径、份量）原样保留，避免复制后丢失“部分缺失”语义；
     * 来源默认改为 {@link #PROVENANCE_COPY}。</p>
     *
     * @param newDate       新日期
     * @param newProvenance 新来源，null 时使用 {@link #PROVENANCE_COPY}
     * @return 尚未入库的副本
     */
    public DietEntry copyAs(LocalDate newDate, String newProvenance) {
        return new DietEntry(0, newDate, meal, name, calories, protein, carbs, fat,
                basis, portionGrams, completeness,
                newProvenance == null ? PROVENANCE_COPY : newProvenance);
    }

    /** 该条记录是否含缺失/估算项（PARTIAL 或 ESTIMATE），用于总计口径提示。 */
    public boolean hasIncompleteNutrition() {
        return PARTIAL.equals(completeness) || ESTIMATE.equals(completeness);
    }
}
