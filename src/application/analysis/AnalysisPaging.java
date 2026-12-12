package application.analysis;

/**
 * 分页请求（AN-01 长历史分页）：按“分析日期轴”切片。
 *
 * <p>分页轴 = 该视图所有序列点日期 ∪ 带日期明细行日期的合并去重升序集合；
 * 一页返回该日期区间内的全部序列点与明细行。totalCount = 日期总数，nextOffset = 下一页偏移。
 * 这样不会把一条序列拆成互不相连的片段，也不影响平滑/聚合（聚合仍用完整窗口计算）。</p>
 *
 * <p>{@code limit=0} 表示不分页（返回全部）；{@code page(pageNumber,pageSize)} 使用 1 起页码。</p>
 */
public record AnalysisPaging(int offset, int limit) {

    public AnalysisPaging {
        if (offset < 0) {
            throw new IllegalArgumentException("分页 offset 不能为负数：" + offset);
        }
        if (limit < 0) {
            throw new IllegalArgumentException("分页 limit 不能为负数：" + limit);
        }
    }

    /** 不分页。 */
    public static AnalysisPaging none() {
        return new AnalysisPaging(0, 0);
    }

    /** 按 offset/limit 分页（limit=0 表示不分页）。 */
    public static AnalysisPaging of(int offset, int limit) {
        return new AnalysisPaging(offset, limit);
    }

    /** 按 1 起页码与页大小分页。 */
    public static AnalysisPaging page(int pageNumber, int pageSize) {
        if (pageNumber < 1) {
            throw new IllegalArgumentException("页码从 1 开始：" + pageNumber);
        }
        if (pageSize < 1) {
            throw new IllegalArgumentException("pageSize 必须 >= 1：" + pageSize);
        }
        return new AnalysisPaging((pageNumber - 1) * pageSize, pageSize);
    }

    /** 是否启用分页。 */
    public boolean isPaged() {
        return limit > 0;
    }

    /** 缓存键。 */
    public String cacheKey() {
        return offset + ":" + limit;
    }

    /** 人类可读口径（导出/日志用）。 */
    public String describe() {
        return isPaged() ? ("offset=" + offset + ", limit=" + limit) : "不分页";
    }
}
