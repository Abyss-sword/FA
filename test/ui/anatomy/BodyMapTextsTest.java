package ui.anatomy;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import util.StoragePaths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 人体肌群图文案纯单测：中英文非空、互不相同，且覆盖无数据/计划/近期/目标与量级区间。
 */
class BodyMapTextsTest {

    @BeforeAll
    static void isolateDataDir() {
        // BodyMapTexts 会读取 LanguageManager；LanguageManager/AppLog 可能写数据目录日志，
        // 按 AGENT.md §8.13 指向临时目录，绝不触碰真实 %APPDATA%。
        String tmp = System.getProperty("java.io.tmpdir", "target");
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY,
                new java.io.File(tmp, "anatomy-texts-test-data").getAbsolutePath());
        StoragePaths.resetForTesting();
    }

    @Test
    void everyMuscleHasDistinctBilingualLabel() {
        BodyMapTexts zh = BodyMapTexts.chinese();
        BodyMapTexts en = BodyMapTexts.english();
        Set<String> zhLabels = new HashSet<>();
        Set<String> enLabels = new HashSet<>();
        for (BodyMuscle muscle : BodyMuscle.values()) {
            String zhLabel = zh.muscleLabel(muscle);
            String enLabel = en.muscleLabel(muscle);
            assertNotNull(zhLabel);
            assertFalse(zhLabel.isBlank(), "中文肌群名不能为空: " + muscle.id());
            assertFalse(enLabel.isBlank(), "英文肌群名不能为空: " + muscle.id());
            assertTrue(zhLabels.add(zhLabel), "中文肌群名重复: " + zhLabel);
            assertTrue(enLabels.add(enLabel), "英文肌群名重复: " + enLabel);
            assertFalse(zhLabel.equals(enLabel), "中英文名不应相同: " + muscle.id());
        }
        assertEquals("胸部 · 上胸", zh.muscleLabel(BodyMuscle.CHEST_UPPER));
        assertEquals("Chest · Upper chest", en.muscleLabel(BodyMuscle.CHEST_UPPER));
        assertEquals("臀部", zh.muscleLabel(BodyMuscle.GLUTES));
    }

    @Test
    void describeSeparatesNoDataPlannedRecentAndTarget() {
        BodyMapTexts zh = BodyMapTexts.chinese();
        MuscleState noData = BodyMapData.state(BodyMuscle.CORE_ABS, 0, 0, 0, 0, null);
        assertTrue(zh.describe(noData).contains("无数据"), zh.describe(noData));
        assertTrue(zh.describe(noData).contains("腹直肌"), zh.describe(noData));

        MuscleState plannedOnly = BodyMapData.state(BodyMuscle.CHEST_UPPER, 0, 0, 0, 5, null);
        String plannedLine = zh.describe(plannedOnly);
        assertTrue(plannedLine.contains("无完成组"), plannedLine);
        assertTrue(plannedLine.contains("计划 5 组"), plannedLine);
        assertTrue(plannedLine.contains("未计入"), plannedLine);

        MuscleState trained = BodyMapData.state(BodyMuscle.BACK_LATS, 12, 8, 4, 3, 2, true);
        String trainedLine = zh.describe(trained);
        assertTrue(trainedLine.contains("12 组"), trainedLine);
        assertTrue(trainedLine.contains("直接 8"), trainedLine);
        assertTrue(trainedLine.contains("间接 4"), trainedLine);
        assertTrue(trainedLine.contains("2 天前"), trainedLine);
        assertTrue(trainedLine.contains("计划 3 组"), trainedLine);
        assertTrue(trainedLine.contains("动作目标"), trainedLine);

        BodyMapTexts en = BodyMapTexts.english();
        String enLine = en.describe(trained);
        assertTrue(enLine.contains("12 sets"), enLine);
        assertTrue(enLine.contains("8 direct"), enLine);
        assertTrue(enLine.contains("4 indirect"), enLine);
        assertTrue(enLine.contains("2 days ago"), enLine);
        assertTrue(enLine.contains("exercise target"), enLine);
    }

    @Test
    void tooltipContainsAllRequestedFields() {
        BodyMapTexts zh = BodyMapTexts.chinese();
        MuscleState state = BodyMapData.state(BodyMuscle.LEGS_QUADS, 6, 4, 2, 4, 0);
        String tooltip = zh.tooltip(state, LevelThresholds.DEFAULT);
        assertTrue(tooltip.contains("工作组：6"), tooltip);
        assertTrue(tooltip.contains("直接 4"), tooltip);
        assertTrue(tooltip.contains("间接 2"), tooltip);
        assertTrue(tooltip.contains("计划：4"), tooltip);
        assertTrue(tooltip.contains("最近训练：今天"), tooltip);
        assertTrue(tooltip.contains("量级：6–11 组"), tooltip);
        String emptyTooltip = zh.tooltip(
                BodyMapData.state(BodyMuscle.LEGS_QUADS, 0, 0, 0, 0, null),
                LevelThresholds.DEFAULT);
        assertTrue(emptyTooltip.contains("量级：无数据"), emptyTooltip);
    }

    @Test
    void legendLevelRangesFollowThresholds() {
        BodyMapTexts zh = BodyMapTexts.chinese();
        LevelThresholds defaults = LevelThresholds.DEFAULT;
        assertEquals("无数据", zh.legendLevel(0, defaults));
        assertEquals("1–5 组", zh.legendLevel(1, defaults));
        assertEquals("6–11 组", zh.legendLevel(2, defaults));
        assertEquals("12–19 组", zh.legendLevel(3, defaults));
        assertEquals("20+ 组", zh.legendLevel(4, defaults));
        LevelThresholds custom = new LevelThresholds(3, 8, 15);
        assertEquals("1–2 组", zh.legendLevel(1, custom));
        assertEquals("3–7 组", zh.legendLevel(2, custom));
        assertEquals("8–14 组", zh.legendLevel(3, custom));
        assertEquals("15+ 组", zh.legendLevel(4, custom));
        assertEquals("1–5 sets", BodyMapTexts.english().legendLevel(1, defaults));
    }

    @Test
    void staticExplanationsAreHonest() {
        BodyMapTexts zh = BodyMapTexts.chinese();
        assertTrue(zh.dataSourceNote().contains("已完成训练组"), zh.dataSourceNote());
        assertTrue(zh.dataSourceNote().contains("不计入"), zh.dataSourceNote());
        assertTrue(zh.disclaimer().contains("非医学") || zh.disclaimer().contains("医学结论"), zh.disclaimer());
        assertTrue(zh.disclaimer().contains("颜色"), zh.disclaimer());
        assertTrue(zh.legendNoData().contains("无数据"), zh.legendNoData());
        assertTrue(zh.legendPlanned().contains("计划"), zh.legendPlanned());
        assertTrue(zh.legendRecentDescription().contains("7"), zh.legendRecentDescription());
        assertFalse(zh.textListTitle().isBlank());
        assertFalse(zh.summaryHeader().isBlank());
        assertFalse(zh.frontCaption().isBlank());
        assertFalse(zh.backCaption().isBlank());
        assertFalse(zh.auxCaption().isBlank());
        assertFalse(zh.detailPlaceholder().isBlank());
    }

    @Test
    void recentTextHandlesTodayAndPluralDays() {
        BodyMapTexts zh = BodyMapTexts.chinese();
        assertEquals("今天", zh.recentText(0));
        assertEquals("1 天前", zh.recentText(1));
        assertEquals("12 天前", zh.recentText(12));
        BodyMapTexts en = BodyMapTexts.english();
        assertEquals("today", en.recentText(0));
        assertEquals("1 day ago", en.recentText(1));
        assertEquals("3 days ago", en.recentText(3));
    }
}

