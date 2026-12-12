package agent.understanding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 时间语义解析：固定"今天"验证边界，避免依赖运行日期。 */
class TimeExpressionParserTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 2); // 周三

    @Test
    @DisplayName("最近 N 天为闭区间滚动窗口")
    void recentDays() {
        TimeRange range = parse("最近 14 天记录了多少天饮食？");
        assertEquals(LocalDate.of(2026, 11, 19), range.from());
        assertEquals(TODAY, range.to());
        assertEquals(14, range.daysInclusive());
        assertEquals(TimeRange.Kind.DAYS, range.kind());

        assertEquals(7, parse("最近七天的训练安排完成了什么？").daysInclusive());
        assertEquals(28, parse("最近 28 天训练了几次？").daysInclusive());
        assertEquals(14, parse("最近两周有几天饮食记录完整").daysInclusive());
    }

    @Test
    @DisplayName("本周为自然周（周一起），上周为上一个自然周")
    void weeks() {
        TimeRange thisWeek = parse("这周练得累不累");
        assertEquals(LocalDate.of(2026, 11, 30), thisWeek.from());
        assertEquals(TODAY, thisWeek.to());

        TimeRange lastWeek = parse("上周训练几次");
        assertEquals(LocalDate.of(2026, 11, 23), lastWeek.from());
        assertEquals(LocalDate.of(2026, 11, 29), lastWeek.to());
    }

    @Test
    @DisplayName("上个月/去年/三个月前按自然月年计算")
    void calendarMonthsAndYears() {
        TimeRange lastMonth = parse("查询上个月的饮食记录");
        assertEquals(LocalDate.of(2026, 11, 1), lastMonth.from());
        assertEquals(LocalDate.of(2026, 11, 30), lastMonth.to());

        TimeRange lastYear = parse("去年的训练记录");
        assertEquals(LocalDate.of(2025, 1, 1), lastYear.from());
        assertEquals(LocalDate.of(2025, 12, 31), lastYear.to());

        TimeRange threeMonthsAgo = parse("三个月前的体重");
        assertEquals(LocalDate.of(2026, 9, 1), threeMonthsAgo.from());
        assertEquals(LocalDate.of(2026, 9, 30), threeMonthsAgo.to());
    }

    @Test
    @DisplayName("四到六个月前保持历史兼容窗口")
    void monthsAgoRange() {
        TimeRange range = parse("查看四到六个月前的训练历史");
        assertEquals(LocalDate.of(2026, 6, 5), range.from());
        assertEquals(LocalDate.of(2026, 8, 4), range.to());
        assertEquals(TimeRange.Kind.MONTHS_AGO, range.kind());
    }

    @Test
    @DisplayName("今天/昨天/前天与明确日期")
    void singleDays() {
        assertEquals(TODAY, parse("今天吃了多少热量？").from());
        assertEquals(TODAY.minusDays(1), parse("昨天的训练").from());
        assertEquals(TODAY.minusDays(2), parse("前天").from());
        assertEquals(LocalDate.of(2026, 11, 5), parse("2026-11-05 的训练").from());
        assertEquals(LocalDate.of(2026, 11, 5), parse("11月5日吃了什么").from());
    }

    @Test
    @DisplayName("未来窗口与最近一次")
    void futureAndLastTime() {
        TimeRange future = parse("未来七天训练日程是什么？");
        assertEquals(LocalDate.of(2026, 12, 3), future.from());
        assertEquals(LocalDate.of(2026, 12, 9), future.to());

        TimeRange nextWeek = parse("下周训练计划怎么安排？");
        assertEquals(LocalDate.of(2026, 12, 7), nextWeek.from());
        assertEquals(LocalDate.of(2026, 12, 13), nextWeek.to());

        TimeRange lastTime = parse("我上次训练是什么时候");
        assertEquals(TODAY.minusDays(6), lastTime.from());
        assertEquals(TODAY, lastTime.to());
    }

    @Test
    @DisplayName("这一个月按 30 天滚动折算")
    void thisMonthWindow() {
        TimeRange range = parse("卧推这一个月做了多少工作组");
        assertEquals(30, range.daysInclusive());
        assertEquals(TODAY.minusDays(29), range.from());
    }

    @Test
    @DisplayName("无法识别时不猜测")
    void unknownReturnsEmpty() {
        assertFalse(TimeExpressionParser.parse("最近恢复状态怎么样", TODAY).isPresent());
        assertFalse(TimeExpressionParser.parse("", TODAY).isPresent());
        assertFalse(TimeExpressionParser.parse(null, TODAY).isPresent());
    }

    @Test
    @DisplayName("中文数字 1–99 可用")
    void chineseNumbers() {
        assertEquals(7, TimeExpressionParser.chineseNumber("七"));
        assertEquals(14, TimeExpressionParser.chineseNumber("十四"));
        assertEquals(20, TimeExpressionParser.chineseNumber("二十"));
        assertEquals(24, TimeExpressionParser.chineseNumber("二十四"));
        assertEquals(2, TimeExpressionParser.chineseNumber("两"));
        assertEquals(-1, TimeExpressionParser.chineseNumber("很多"));
    }

    private static TimeRange parse(String text) {
        Optional<TimeRange> range = TimeExpressionParser.parse(text, TODAY);
        assertTrue(range.isPresent(), "应能解析：" + text);
        return range.get();
    }
}
