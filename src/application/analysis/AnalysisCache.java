package application.analysis;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 会话内分析结果 LRU 缓存（AN-01）：键含视图/时间窗/过滤/分页/数据指纹/计划/算法选项。
 *
 * <p>失效策略：</p>
 * <ul>
 *   <li>数据指纹变化 → 键不同 → 自动重算（插入/删除/修改记录后指纹变化）；</li>
 *   <li>{@link #invalidateAll()} 供“编辑完成/导入/迁移”等已知变更点显式清空；</li>
 *   <li>超过容量按 LRU 淘汰，避免长时间会话内存无限增长。</li>
 * </ul>
 *
 * <p>线程安全：内部同步；可在后台线程查询，UI 线程读取统计。</p>
 */
public final class AnalysisCache {

    /** 缓存键：所有会改变结果的输入都在键里。 */
    public record Key(AnalysisView view, String windowSpec, LocalDate windowStart, LocalDate windowEnd,
                      String filterKey, String pagingKey, String dataVersion, String planName,
                      String planUuid, String optionsKey) {

        public Key {
            if (view == null || dataVersion == null || dataVersion.isBlank()) {
                throw new IllegalArgumentException("缓存键缺少视图或数据版本");
            }
            windowSpec = windowSpec == null ? "" : windowSpec;
            windowStart = windowStart == null ? LocalDate.MIN : windowStart;
            windowEnd = windowEnd == null ? LocalDate.MAX : windowEnd;
            filterKey = filterKey == null ? "" : filterKey;
            pagingKey = pagingKey == null ? "" : pagingKey;
            planName = planName == null ? "" : planName;
            planUuid = planUuid == null ? "" : planUuid;
            optionsKey = optionsKey == null ? "" : optionsKey;
        }
    }

    /** 缓存统计（测试/诊断用）。 */
    public record Stats(long hits, long misses, long evictions, int size, int maxEntries) {
        /** 命中率；无请求时为 0。 */
        public double hitRate() {
            long total = hits + misses;
            return total == 0 ? 0.0 : (double) hits / total;
        }
    }

    /** 默认容量（条结果）。 */
    public static final int DEFAULT_MAX_ENTRIES = 16;

    private final int maxEntries;
    private final LinkedHashMap<Key, AnalysisResult> entries;
    private long hits;
    private long misses;
    private long evictions;

    public AnalysisCache() {
        this(DEFAULT_MAX_ENTRIES);
    }

    public AnalysisCache(int maxEntries) {
        if (maxEntries < 1) {
            throw new IllegalArgumentException("缓存容量必须 >= 1：" + maxEntries);
        }
        this.maxEntries = maxEntries;
        this.entries = new LinkedHashMap<>(maxEntries * 2, 0.75f, true);
    }

    /** 读取；未命中返回 null（同时计入命中/未命中统计）。 */
    public synchronized AnalysisResult get(Key key) {
        if (key == null) {
            misses++;
            return null;
        }
        AnalysisResult result = entries.get(key);
        if (result == null) {
            misses++;
            return null;
        }
        hits++;
        return result;
    }

    /** 查询缓存但不算命中/未命中（诊断用）。 */
    public synchronized AnalysisResult peek(Key key) {
        return key == null ? null : entries.get(key);
    }

    /** 写入；超容量按 LRU 淘汰最久未使用项。 */
    public synchronized void put(Key key, AnalysisResult result) {
        if (key == null || result == null) {
            throw new IllegalArgumentException("缓存键与结果不能为空");
        }
        entries.put(key, result);
        while (entries.size() > maxEntries) {
            Map.Entry<Key, AnalysisResult> eldest = entries.entrySet().iterator().next();
            entries.remove(eldest.getKey());
            evictions++;
        }
    }

    /** 显式失效全部缓存（编辑完成、数据导入、迁移后调用）。 */
    public synchronized void invalidateAll() {
        entries.clear();
    }

    /** 移除单个键。 */
    public synchronized boolean invalidate(Key key) {
        return entries.remove(key) != null;
    }

    /** 当前缓存条数。 */
    public synchronized int size() {
        return entries.size();
    }

    /** 统计快照。 */
    public synchronized Stats stats() {
        return new Stats(hits, misses, evictions, entries.size(), maxEntries);
    }
}
