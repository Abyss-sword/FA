package application.analysis;

/**
 * 分页结果信息：请求的页 + 日期轴总数 + 下一页偏移。
 *
 * <p>{@code nextOffset == null} 表示已到最后一页；{@code hasMore} 与之一致。
 * 未启用分页时 totalCount 仍返回完整日期轴数量，方便 UI 决定是否分页。</p>
 */
public record AnalysisPage(int offset, int limit, int totalCount, Integer nextOffset, boolean hasMore) {

    public AnalysisPage {
        if (offset < 0 || limit < 0 || totalCount < 0) {
            throw new IllegalArgumentException("分页信息不能为负数");
        }
        if (nextOffset != null && nextOffset < 0) {
            throw new IllegalArgumentException("nextOffset 不能为负数");
        }
        if (hasMore != (nextOffset != null)) {
            throw new IllegalArgumentException("hasMore 与 nextOffset 必须一致");
        }
    }

    /** 不分页结果：totalCount 为完整日期轴数量。 */
    public static AnalysisPage unpaged(int totalCount) {
        return new AnalysisPage(0, 0, totalCount, null, false);
    }

    /** 分页结果。 */
    public static AnalysisPage of(int offset, int limit, int totalCount) {
        if (limit <= 0) {
            return unpaged(totalCount);
        }
        int effectiveOffset = Math.min(offset, totalCount);
        int end = Math.min(totalCount, effectiveOffset + limit);
        Integer next = end < totalCount ? Integer.valueOf(end) : null;
        return new AnalysisPage(effectiveOffset, limit, totalCount, next, next != null);
    }

    /** 本页实际返回的日期数（最后页可能小于 limit；未分页时等于 totalCount）。 */
    public int returnedCount() {
        if (limit <= 0) {
            return totalCount;
        }
        return Math.max(0, Math.min(totalCount, offset + limit) - offset);
    }
}
