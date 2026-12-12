package intelligence.nutrition;

/**
 * 用户自报性别：只用于选择基础能量消耗公式的常数项。
 *
 * <p>UNSPECIFIED 表示用户未提供；算法不得从姓名、照片或 AI 推断，
 * 未提供时冷启动退回明确的粗略起点（体重×30）并在输出中标注。</p>
 */
public enum Sex {
    /** 男性。 */
    MALE,
    /** 女性。 */
    FEMALE,
    /** 未提供。 */
    UNSPECIFIED
}
