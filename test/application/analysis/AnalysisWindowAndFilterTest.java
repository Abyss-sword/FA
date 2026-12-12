package application.analysis;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 时间窗/过滤/分页契约测试（纯逻辑，不碰数据库）。 */
class AnalysisWindowAndFilterTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 30);

    @Test
    @DisplayName("时间窗解析：7D/30D/90D/ALL/CUSTOM 都能得到稳定 spec 与范围")
    void parsesAndResolvesWindows() {
        AnalysisWindow.Resolved week = AnalysisWindow.parse("7D").resolve(TODAY);
        assertEquals(AnalysisWindow.Kind.LAST_7_DAYS, week.kind());
        assertEquals(LocalDate.of(2026, 11, 24), week.start());
        assertEquals(TODAY, week.end());
        assertEquals(7, week.days(week.start()));

        AnalysisWindow.Resolved month = AnalysisWindow.parse("30").resolve(TODAY);
        assertEquals(AnalysisWindow.Kind.LAST_30_DAYS, month.kind());
        assertEquals(LocalDate.of(2026, 11, 1), month.start());
        assertEquals(30, month.days(month.start()));

        AnalysisWindow.Resolved quarter = AnalysisWindow.parse("90D").resolve(TODAY);
        assertEquals(LocalDate.of(2026, 9, 2), quarter.start());

        AnalysisWindow.Resolved all = AnalysisWindow.all().resolve(TODAY);
        assertNull(all.start());
        assertTrue(all.allHistory());
        assertTrue(all.contains(LocalDate.of(2000, 1, 1)));
        assertFalse(all.contains(LocalDate.of(2026, 12, 1)));

        AnalysisWindow.Resolved custom = AnalysisWindow.parse("CUSTOM:2026-01-01:2026-01-31").resolve(TODAY);
        assertEquals(LocalDate.of(2026, 1, 1), custom.start());
        assertEquals(LocalDate.of(2026, 1, 31), custom.end());
        assertEquals("CUSTOM:2026-01-01:2026-01-31", custom.spec());
        assertTrue(custom.contains(LocalDate.of(2026, 1, 15)));
        assertFalse(custom.contains(LocalDate.of(2026, 2, 1)));

        AnalysisWindow.Resolved dotted = AnalysisWindow.parse("2026-02-01..2026-02-05").resolve(TODAY);
        assertEquals(AnalysisWindow.Kind.CUSTOM, dotted.kind());
    }

    @Test
    @DisplayName("时间窗非法输入显式报错，不静默回退默认值")
    void rejectsInvalidWindows() {
        assertThrows(IllegalArgumentException.class, () -> AnalysisWindow.parse("12D"));
        assertThrows(IllegalArgumentException.class, () -> AnalysisWindow.parse("CUSTOM:2026-02-01"));
        assertThrows(IllegalArgumentException.class, () -> AnalysisWindow.parse("CUSTOM:2026-02-30:2026-03-01"));
        assertThrows(IllegalArgumentException.class,
                () -> AnalysisWindow.custom(LocalDate.of(2026, 3, 1), LocalDate.of(2026, 2, 1)));
        assertThrows(IllegalArgumentException.class, () -> AnalysisWindow.forDays(14));
        assertThrows(IllegalArgumentException.class, () -> AnalysisWindow.last30Days().resolve(null));
    }

    @Test
    @DisplayName("过滤条件可空、可组合，并提供稳定缓存键与中文口径")
    void filterContract() {
        AnalysisFilter none = AnalysisFilter.none();
        assertTrue(none.isEmpty());
        assertTrue(none.matchesExercise("卧推"));
        assertTrue(none.matchesPlanVersion(null));

        AnalysisFilter filter = AnalysisFilter.none()
                .withExercise(" 卧推 ")
                .withMuscleGroup(model.MuscleGroup.CHEST)
                .withPlanVersion("ver-1");
        assertEquals("卧推", filter.exerciseName());
        assertTrue(filter.matchesExercise("卧推"));
        assertFalse(filter.matchesExercise("划船"));
        assertTrue(filter.matchesPlanVersion("ver-1"));
        assertFalse(filter.matchesPlanVersion("ver-2"));
        assertTrue(filter.cacheKey().contains("muscle=CHEST"));
        assertTrue(filter.describe().contains("卧推"));
        assertTrue(filter.describe().contains("胸部"));
    }

    @Test
    @DisplayName("分页：offset/limit 与 1 起页码等价，非法参数报错")
    void pagingContract() {
        AnalysisPaging paging = AnalysisPaging.page(2, 50);
        assertEquals(50, paging.offset());
        assertEquals(50, paging.limit());
        assertTrue(paging.isPaged());
        assertFalse(AnalysisPaging.none().isPaged());
        assertThrows(IllegalArgumentException.class, () -> AnalysisPaging.page(0, 10));
        assertThrows(IllegalArgumentException.class, () -> AnalysisPaging.of(-1, 10));

        AnalysisPage page = AnalysisPage.of(50, 50, 120);
        assertEquals(50, page.offset());
        assertEquals(120, page.totalCount());
        assertEquals(100, page.nextOffset());
        assertEquals(50, page.returnedCount());
        assertTrue(page.hasMore());

        AnalysisPage last = AnalysisPage.of(100, 50, 120);
        assertNull(last.nextOffset());
        assertEquals(20, last.returnedCount());
        assertFalse(last.hasMore());

        AnalysisPage beyond = AnalysisPage.of(999, 50, 120);
        assertEquals(120, beyond.offset());
        assertEquals(0, beyond.returnedCount());
        assertNull(beyond.nextOffset());
    }

    @Test
    @DisplayName("视图枚举支持 id/枚举名/中文标题解析")
    void viewParsing() {
        assertEquals(AnalysisView.BODY, AnalysisView.parse("body"));
        assertEquals(AnalysisView.BODY, AnalysisView.parse("身体变化"));
        assertEquals(AnalysisView.MUSCLE_VOLUME, AnalysisView.parse("MUSCLE_VOLUME"));
        assertEquals(AnalysisView.CYCLE_REVIEW, AnalysisView.parse("cycle-review"));
        assertThrows(IllegalArgumentException.class, () -> AnalysisView.parse("unknown-view"));
    }
}
