package intelligence;

/**
 * 指标数据完整度：先说明数据够不够，再谈数值，避免把缺失当 0。
 */
public enum DataCompleteness {
    /** 关键输入齐全，按本算法口径可完整计算。 */
    FULL,
    /** 可计算但存在被排除的组/未知字段/口径限制，读取时必须同时看 qualityFlags。 */
    PARTIAL,
    /** 数据不足或不可计算，value 应为 null，而不是 0。 */
    INSUFFICIENT;

    /** 是否至少能读到一个值。 */
    public boolean hasValue() {
        return this != INSUFFICIENT;
    }

    /** 取两者中更差的一档（用于聚合）。 */
    public static DataCompleteness worst(DataCompleteness left, DataCompleteness right) {
        if (left == null) {
            return right == null ? INSUFFICIENT : right;
        }
        if (right == null) {
            return left;
        }
        return left.ordinal() >= right.ordinal() ? left : right;
    }
}
