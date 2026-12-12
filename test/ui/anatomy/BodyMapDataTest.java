package ui.anatomy;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import model.MuscleGroup;
import org.junit.jupiter.api.Test;
import service.ExerciseCatalog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 人体肌群图数据契约纯单测（M3 SVG 人体肌群图）。
 *
 * <p>覆盖：sets→level 边界、planned-only 不产生完成量、recentDays 标记、缺失/0 组为灰色、
 * 区域与动作库 regionKeys 对齐、图例/免责声明内容、SVG 几何覆盖。全部不需要 JavaFX 工具包。
 */
class BodyMapDataTest {

    @Test
    void defaultThresholdsMapVolumeBuckets() {
        LevelThresholds thresholds = LevelThresholds.DEFAULT;
        assertEquals(new LevelThresholds(6, 12, 20), thresholds);
        assertEquals(0, thresholds.levelOf(0));
        assertEquals(0, thresholds.levelOf(-5));
        assertEquals(1, thresholds.levelOf(1));
        assertEquals(1, thresholds.levelOf(5));
        assertEquals(2, thresholds.levelOf(6));
        assertEquals(2, thresholds.levelOf(11));
        assertEquals(3, thresholds.levelOf(12));
        assertEquals(3, thresholds.levelOf(19));
        assertEquals(4, thresholds.levelOf(20));
        assertEquals(4, thresholds.levelOf(1000));
    }

    @Test
    void customThresholdsAreHonoredAndValidated() {
        LevelThresholds thresholds = new LevelThresholds(3, 8, 15);
        assertEquals(1, thresholds.levelOf(1));
        assertEquals(1, thresholds.levelOf(2));
        assertEquals(2, thresholds.levelOf(3));
        assertEquals(2, thresholds.levelOf(7));
        assertEquals(3, thresholds.levelOf(8));
        assertEquals(3, thresholds.levelOf(14));
        assertEquals(4, thresholds.levelOf(15));
        assertEquals(8, thresholds.minSetsForLevel(3));
        assertEquals(14, thresholds.maxSetsForLevel(3));
        assertEquals(Integer.MAX_VALUE, thresholds.maxSetsForLevel(4));
        assertThrows(IllegalArgumentException.class, () -> new LevelThresholds(1, 3, 5));
        assertThrows(IllegalArgumentException.class, () -> new LevelThresholds(5, 5, 10));
        assertThrows(IllegalArgumentException.class, () -> new LevelThresholds(5, 10, 10));
        assertThrows(IllegalArgumentException.class, () -> thresholds.minSetsForLevel(5));
    }

    @Test
    void completedSetsDriveLevelAndPlannedSetsNeverDo() {
        MuscleState empty = BodyMapData.state(BodyMuscle.CHEST_UPPER, 0, 0, 0, 0, null);
        assertEquals(0, empty.level());
        assertFalse(empty.hasData());
        assertFalse(empty.plannedOnly());

        MuscleState plannedOnly = BodyMapData.state(BodyMuscle.CHEST_UPPER, 0, 0, 0, 8, null);
        assertEquals(0, plannedOnly.level(), "planned-only 不得产生完成量级别");
        assertFalse(plannedOnly.hasData());
        assertTrue(plannedOnly.plannedOnly());
        assertEquals(8, plannedOnly.plannedSets());

        MuscleState mixed = BodyMapData.state(BodyMuscle.BACK_LATS, 4, 3, 1, 20, 1);
        assertEquals(4, mixed.sets());
        assertEquals(1, mixed.level(), "level 只由完成组 4 推导，20 个计划组不得拉高");
        assertTrue(mixed.hasData());
        assertFalse(mixed.plannedOnly());
        assertEquals(20, mixed.plannedSets());
    }

    @Test
    void setsAreNormalizedAboveDirectPlusIndirect() {
        MuscleState state = BodyMapData.state(BodyMuscle.SHOULDERS_FRONT, 2, 3, 2, 0, null);
        assertEquals(5, state.sets());
        assertEquals(1, state.level());
        MuscleState negative = BodyMapData.state(BodyMuscle.SHOULDERS_FRONT, -3, -2, -1, -9, null);
        assertEquals(0, negative.sets());
        assertEquals(0, negative.level());
        assertEquals(0, negative.plannedSets());
    }

    @Test
    void recentDaysMarkingUsesSevenDayWindow() {
        assertTrue(BodyMapData.isRecent(0));
        assertTrue(BodyMapData.isRecent(7));
        assertFalse(BodyMapData.isRecent(8));
        assertFalse(BodyMapData.isRecent(null));
        MuscleState today = BodyMapData.state(BodyMuscle.CORE_ABS, 3, 3, 0, 0, 0);
        assertTrue(today.isRecent(BodyMapData.RECENT_WINDOW_DAYS));
        MuscleState old = BodyMapData.state(BodyMuscle.CORE_ABS, 3, 3, 0, 0, 30);
        assertTrue(old.recentDays() != null);
        assertFalse(old.isRecent(BodyMapData.RECENT_WINDOW_DAYS));
        MuscleState unknown = BodyMapData.state(BodyMuscle.CORE_ABS, 3, 3, 0, 0, -4);
        assertEquals(null, unknown.recentDays(), "负数天数按未知处理");
        assertFalse(unknown.isRecent(BodyMapData.RECENT_WINDOW_DAYS));
    }

    @Test
    void muscleStateRejectsInconsistentLevel() {
        assertThrows(IllegalArgumentException.class,
                () -> new MuscleState(BodyMuscle.CORE_ABS, 0, 0, 0, 0, null, false, 2, false));
        assertThrows(IllegalArgumentException.class,
                () -> new MuscleState(BodyMuscle.CORE_ABS, 3, 3, 0, 0, null, true, 0, false));
        assertThrows(IllegalArgumentException.class,
                () -> new MuscleState(BodyMuscle.CORE_ABS, 3, 3, 0, 0, null, true, 9, false));
    }

    @Test
    void emptyModelIsAllGrayWithLegendAndDisclaimer() {
        BodyMapTexts texts = BodyMapTexts.chinese();
        BodyMapModel model = BodyMapData.emptyModel(texts);
        assertEquals(BodyMuscle.values().length, model.states().size());
        for (MuscleState state : model.states()) {
            assertEquals(0, state.level(), "空模型所有区域应为 level 0: " + state.muscleId());
            assertFalse(state.hasData());
            assertEquals(0, state.plannedSets());
        }
        assertFalse(model.hasAnyData());
        List<String> legend = new ArrayList<>();
        for (LegendEntry entry : model.legend()) {
            legend.add(entry.label());
        }
        assertTrue(legend.contains(texts.legendNoData()), "图例必须包含“无数据=灰色”：" + legend);
        assertTrue(legend.contains(texts.legendPlanned()), "图例必须包含计划中");
        assertTrue(legend.contains(texts.legendRecent()), "图例必须包含近期训练");
        assertTrue(legend.contains(texts.legendLevel(1, LevelThresholds.DEFAULT)));
        assertTrue(legend.contains(texts.legendLevel(4, LevelThresholds.DEFAULT)));
        assertFalse(model.disclaimer().isBlank());
        assertTrue(model.disclaimer().contains("颜色"), "免责声明必须说明颜色语义");
        assertTrue(model.disclaimer().contains("医学"), "免责声明必须排除医学结论");
        assertFalse(model.dataSourceNote().isBlank());
        assertTrue(model.findState("not-a-muscle").isEmpty());
        assertFalse(model.hasAnyPlanned());
    }

    @Test
    void modelFillsMissingMusclesAndAddsTargetLegend() {
        BodyMapTexts texts = BodyMapTexts.chinese();
        List<MuscleState> states = List.of(
                BodyMapData.state(BodyMuscle.BACK_LATS, 12, 8, 4, 2, 1),
                BodyMapData.state(BodyMuscle.CHEST_UPPER, 0, 0, 0, 4, null, true));
        BodyMapModel model = BodyMapData.model(states, "本周", texts);
        assertEquals(BodyMuscle.values().length, model.states().size());
        assertEquals("本周", model.windowLabel());
        assertEquals(12, model.stateOf(BodyMuscle.BACK_LATS).sets());
        assertEquals(3, model.stateOf(BodyMuscle.BACK_LATS).level());
        assertEquals(0, model.stateOf(BodyMuscle.LEGS_QUADS).level());
        assertEquals(List.of(BodyMuscle.CHEST_UPPER), model.targetMuscles());
        assertTrue(model.hasAnyData());
        assertTrue(model.hasAnyPlanned());
        assertTrue(model.legend().stream().anyMatch(LegendEntry::target), "有动作目标时应追加目标图例");
        assertTrue(model.legend().stream().anyMatch(LegendEntry::noData));
    }

    @Test
    void bodyMusclesAlignWithExerciseCatalogRegions() {
        Set<String> ids = new java.util.HashSet<>();
        for (BodyMuscle muscle : BodyMuscle.values()) {
            assertNotNull(muscle.id());
            assertFalse(muscle.id().isBlank());
            assertTrue(ids.add(muscle.id()), "肌群 id 必须唯一: " + muscle.id());
            assertNotNull(muscle.muscleGroup());
            assertNotNull(muscle.view());
        }
        int regionCount = 0;
        for (MuscleGroup group : MuscleGroup.values()) {
            for (String regionKey : ExerciseCatalog.regionKeys(group)) {
                regionCount++;
                assertTrue(BodyMuscle.fromRegionKey(regionKey).isPresent(),
                        "人体图缺少动作库区域: " + group + "/" + regionKey);
                assertTrue(BodyMuscle.fromMuscleGroupAndRegion(group, regionKey).isPresent(),
                        "按大肌群 + 区域查找失败: " + group + "/" + regionKey);
            }
        }
        assertEquals(19, regionCount, "动作库细分区域数量变化时需同步人体图");
        assertEquals(regionCount, BodyMuscle.regionKeys().size());
        assertEquals(BodyMuscle.GLUTES, BodyMuscle.fromMuscleGroupAndRegion(MuscleGroup.GLUTES, null).orElseThrow());
        assertEquals(BodyMuscle.CALVES, BodyMuscle.fromMuscleGroupAndRegion(MuscleGroup.CALVES, null).orElseThrow());
        assertEquals(BodyMuscle.NECK, BodyMuscle.fromMuscleGroupAndRegion(MuscleGroup.NECK, null).orElseThrow());
        assertEquals(BodyMuscle.CARDIO, BodyMuscle.fromMuscleGroupAndRegion(MuscleGroup.CARDIO, null).orElseThrow());
        assertTrue(BodyMuscle.fromMuscleGroupAndRegion(MuscleGroup.CHEST, null).isEmpty(),
                "多个细分区域的大肌群不能无区域地映射到单个区域");
        assertTrue(BodyMuscle.fromId("unknown").isEmpty());
        assertTrue(BodyMuscle.fromRegionKey("").isEmpty());
    }

    @Test
    void geometryCoversEveryRegion() {
        assertTrue(BodyMuscleGeometry.hasGeometryForAll(), "每个区域都必须有 SVG 几何数据");
        for (BodyMuscle muscle : BodyMuscle.values()) {
            String path = BodyMuscleGeometry.musclePath(muscle);
            assertTrue(path.startsWith("M"), "SVG path 必须以 M 开始: " + muscle.id());
            assertTrue(path.length() > 15, "SVG path 太短，可能缺几何: " + muscle.id());
        }
        List<String> silhouette = BodyMuscleGeometry.silhouettePaths();
        assertTrue(silhouette.size() >= 6, "人体轮廓至少应包含头/躯干/四肢多个部分");
        for (String path : silhouette) {
            assertTrue(path.startsWith("M"), "轮廓 path 必须以 M 开始");
        }
        assertTrue(BodyMuscleGeometry.auxPillPath().startsWith("M"));
        assertThrows(IllegalArgumentException.class, () -> BodyMuscleGeometry.musclePath(null));
    }

    @Test
    void englishTextsRemainBilingual() {
        BodyMapTexts english = BodyMapTexts.english();
        assertEquals("No data", english.noDataLabel());
        assertTrue(english.legendNoData().contains("No data"));
        assertTrue(english.legendLevel(1, LevelThresholds.DEFAULT).contains("sets"));
        String noDataLine = english.describe(BodyMapData.state(BodyMuscle.CORE_ABS, 0, 0, 0, 0, null));
        assertTrue(noDataLine.contains("No data"), noDataLine);
        assertTrue(english.disclaimer().toLowerCase(java.util.Locale.ROOT).contains("medical"));
        assertFalse(BodyMapTexts.chinese().noDataLabel().equals(english.noDataLabel()));
    }

    @Test
    void defaultLegendHasLevelsPlannedRecentAndTargetOption() {
        BodyMapTexts texts = BodyMapTexts.chinese();
        List<LegendEntry> legend = BodyMapData.defaultLegend(texts, LevelThresholds.DEFAULT);
        assertEquals(7, legend.size(), "默认图例 = 无数据 + 4 档 + 计划中 + 近期");
        assertEquals("no-data", legend.get(0).id());
        assertEquals(0, legend.get(0).level());
        assertTrue(legend.get(0).noData());
        for (int level = 1; level <= 4; level++) {
            LegendEntry entry = legend.get(level);
            assertEquals("level-" + level, entry.id());
            assertEquals(level, entry.level());
            assertFalse(entry.label().isBlank());
        }
        assertTrue(legend.get(5).planned());
        assertTrue(legend.get(6).recent());
        List<LegendEntry> withTarget = BodyMapData.defaultLegend(texts, LevelThresholds.DEFAULT, true);
        assertEquals(8, withTarget.size());
        assertTrue(withTarget.get(7).target());
    }
}

