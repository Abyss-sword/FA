package application.analysis;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import model.TrainingPlan;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AnalysisCache 测试：同数据命中、插入/修改/删除导致指纹变化重算、显式失效、LRU 淘汰。 */
class AnalysisCacheTest {

    private static final LocalDate START = LocalDate.of(2026, 11, 1);
    private static final LocalDate END = LocalDate.of(2026, 11, 30);

    @BeforeEach
    void setUp() {
        AnalysisDbHarness.clearAll();
    }

    private static AnalysisWindow window() {
        return AnalysisWindow.custom(START, END);
    }

    @Test
    @DisplayName("同数据重复查询命中缓存；插入/修改/删除记录后指纹变化触发重算")
    void fingerprintInvalidatesCacheOnDataChanges() {
        AnalysisDbHarness.saveBody(LocalDate.of(2026, 11, 2), 80.0, null, null);
        AnalysisDbHarness.saveBody(LocalDate.of(2026, 11, 3), 80.4, null, null);
        AnalysisDbHarness.saveBody(LocalDate.of(2026, 11, 4), 80.8, null, null);
        AnalysisService service = AnalysisDbHarness.service();
        TrainingPlan plan = AnalysisDbHarness.plan("CACHE-PLAN");

        AnalysisResult first = service.query(plan, AnalysisView.BODY, window(), AnalysisFilter.none());
        assertEquals(3, first.totalCount());
        assertEquals(1, service.cacheStats().misses());
        assertEquals(0, service.cacheStats().hits());
        String version1 = first.dataVersion();

        AnalysisResult second = service.query(plan, AnalysisView.BODY, window(), AnalysisFilter.none());
        assertEquals(1, service.cacheStats().hits(), "同数据第二次查询必须命中缓存");
        assertEquals(version1, second.dataVersion());
        assertEquals(3, second.totalCount());

        AnalysisDbHarness.saveBody(LocalDate.of(2026, 11, 5), 81.2, null, null);
        AnalysisResult afterInsert = service.query(plan, AnalysisView.BODY, window(), AnalysisFilter.none());
        assertEquals(2, service.cacheStats().misses(), "插入记录后指纹变化，必须重算");
        assertEquals(4, afterInsert.totalCount());
        assertNotEquals(version1, afterInsert.dataVersion());
        String version2 = afterInsert.dataVersion();

        AnalysisDbHarness.saveBody(LocalDate.of(2026, 11, 3), 88.0, null, null);
        AnalysisResult afterUpdate = service.query(plan, AnalysisView.BODY, window(), AnalysisFilter.none());
        assertEquals(3, service.cacheStats().misses(), "修改已有记录（聚合值变化）必须重算");
        assertNotEquals(version2, afterUpdate.dataVersion());
        assertEquals(88.0, afterUpdate.seriesById("body.weight").orElseThrow().points().get(1).rawValue(),
                1e-9);

        assertTrue(AnalysisDbHarness.deleteBody(LocalDate.of(2026, 11, 2)));
        AnalysisResult afterDelete = service.query(plan, AnalysisView.BODY, window(), AnalysisFilter.none());
        assertEquals(4, service.cacheStats().misses(), "删除记录后指纹变化，必须重算");
        assertEquals(3, afterDelete.totalCount());
    }

    @Test
    @DisplayName("显式 invalidateAll() 清空缓存并强制重算")
    void explicitInvalidationForcesRecompute() {
        AnalysisDbHarness.saveBody(LocalDate.of(2026, 11, 2), 80.0, null, null);
        AnalysisService service = AnalysisDbHarness.service();
        TrainingPlan plan = AnalysisDbHarness.plan("CACHE-INVALIDATE");
        service.query(plan, AnalysisView.BODY, window(), AnalysisFilter.none());
        service.query(plan, AnalysisView.BODY, window(), AnalysisFilter.none());
        assertEquals(1, service.cacheStats().hits());
        assertEquals(1, service.cache().size());

        service.invalidateAll();
        assertEquals(0, service.cache().size());
        service.query(plan, AnalysisView.BODY, window(), AnalysisFilter.none());
        assertEquals(2, service.cacheStats().misses());
    }

    @Test
    @DisplayName("缓存键区分时间窗/过滤/分页/算法选项")
    void cacheKeyIncludesQueryShape() {
        AnalysisDbHarness.saveBody(LocalDate.of(2026, 11, 2), 80.0, null, null);
        AnalysisService service = AnalysisDbHarness.service();
        TrainingPlan plan = AnalysisDbHarness.plan("CACHE-KEYS");
        service.query(plan, AnalysisView.BODY, window(), AnalysisFilter.none());
        long missesAfterFirst = service.cacheStats().misses();
        service.query(plan, AnalysisView.BODY, AnalysisWindow.last7Days(), AnalysisFilter.none());
        assertEquals(missesAfterFirst + 1, service.cacheStats().misses(), "不同时间窗必须是不同缓存键");
        service.query(plan, AnalysisView.BODY, window(), AnalysisFilter.ofExercise("卧推"));
        assertEquals(missesAfterFirst + 2, service.cacheStats().misses(), "不同过滤必须是不同缓存键");
        service.query(plan, AnalysisView.BODY, window(), AnalysisFilter.none(), AnalysisPaging.page(1, 1));
        assertEquals(missesAfterFirst + 3, service.cacheStats().misses(), "不同分页必须是不同缓存键");
    }

    @Test
    @DisplayName("LRU：超过容量淘汰最久未使用项，统计可观察")
    void lruEvictsLeastRecentlyUsed() {
        AnalysisDbHarness.saveBody(LocalDate.of(2026, 11, 2), 80.0, null, null);
        AnalysisService service = AnalysisDbHarness.service();
        TrainingPlan plan = AnalysisDbHarness.plan("CACHE-LRU");
        service.query(plan, AnalysisView.BODY, AnalysisWindow.last7Days(), AnalysisFilter.none());
        service.query(plan, AnalysisView.BODY, AnalysisWindow.last30Days(), AnalysisFilter.none());
        service.query(plan, AnalysisView.BODY, AnalysisWindow.last90Days(), AnalysisFilter.none());
        AnalysisCache.Stats stats = service.cacheStats();
        assertEquals(3, stats.misses());
        assertEquals(3, stats.size(), "默认容量 16 时三个不同窗口应各占一条缓存");

        AnalysisCache small = new AnalysisCache(2);
        AnalysisCache.Key key1 = new AnalysisCache.Key(AnalysisView.BODY, "7D", LocalDate.of(2026, 11, 24),
                LocalDate.of(2026, 11, 30), "", "", "v1", "plan", "uuid", "opt");
        AnalysisCache.Key key2 = new AnalysisCache.Key(AnalysisView.BODY, "30D", LocalDate.of(2026, 11, 1),
                LocalDate.of(2026, 11, 30), "", "", "v1", "plan", "uuid", "opt");
        AnalysisCache.Key key3 = new AnalysisCache.Key(AnalysisView.BODY, "90D", LocalDate.of(2026, 9, 2),
                LocalDate.of(2026, 11, 30), "", "", "v1", "plan", "uuid", "opt");
        small.put(key1, service.query(plan, AnalysisView.BODY, AnalysisWindow.last7Days(),
                AnalysisFilter.none()));
        small.put(key2, service.query(plan, AnalysisView.BODY, AnalysisWindow.last30Days(),
                AnalysisFilter.none()));
        small.put(key3, service.query(plan, AnalysisView.BODY, AnalysisWindow.last90Days(),
                AnalysisFilter.none()));
        assertEquals(2, small.size());
        assertEquals(1, small.stats().evictions());
        assertNull(small.peek(key1), "最久未使用的 key1 应被淘汰");
        assertNotNull(small.peek(key2));
        assertNotNull(small.peek(key3));
    }
}
