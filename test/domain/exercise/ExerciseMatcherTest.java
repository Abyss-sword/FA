package domain.exercise;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import intelligence.TrackingType;
import model.MuscleGroup;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 名称匹配器：规范名/别名/双语/版本变式/包含关系/未知候选（纯内存）。 */
class ExerciseMatcherTest {

    private ExerciseMatcher matcher;
    private String benchId;
    private String dumbbellId;

    @BeforeEach
    void setUp() {
        ExerciseRecord bench = record("杠铃卧推", "Barbell Bench Press",
                List.of("杠铃卧推", "Barbell Bench Press", "卧推"));
        ExerciseRecord dumbbell = record("哑铃卧推", "Dumbbell Bench Press",
                List.of("哑铃卧推", "Dumbbell Bench Press"));
        ExerciseRecord inclineVariant = record("上斜悍马机推胸 (版本2)", null,
                List.of("上斜悍马机推胸 (版本2)"));
        ExerciseRecord inclineBase = record("上斜悍马机推胸", null,
                List.of("上斜悍马机推胸"));
        benchId = bench.exerciseId();
        dumbbellId = dumbbell.exerciseId();
        matcher = new ExerciseMatcher(List.of(bench, dumbbell, inclineVariant, inclineBase));
    }

    private static ExerciseRecord record(String nameZh, String nameEn, List<String> aliases) {
        return new ExerciseRecord(ExerciseIds.builtinId(nameZh), nameZh, nameEn, aliases,
                TrackingType.WEIGHT_REPS, null, null, List.of(MuscleGroup.CHEST), List.of(),
                null, ExerciseSource.BUILTIN, null, false, true);
    }

    @Test
    @DisplayName("规范中文名/英文名/唯一别名精确命中 HIGH")
    void exactMatchesAreHigh() {
        ExerciseResolution name = matcher.match("杠铃卧推");
        assertTrue(name.matched());
        assertEquals(MatchConfidence.HIGH, name.confidence());
        assertEquals(benchId, name.exerciseId());

        ExerciseResolution english = matcher.match("barbell bench press");
        assertEquals(MatchConfidence.HIGH, english.confidence());
        assertEquals(benchId, english.exerciseId());

        ExerciseResolution alias = matcher.match("卧推");
        assertEquals(MatchConfidence.HIGH, alias.confidence());
        assertEquals(benchId, alias.exerciseId());
        assertEquals("卧推", alias.matchedAlias());

        ExerciseResolution normalized = matcher.match("  杠铃　卧推 ");
        assertEquals(benchId, normalized.exerciseId());
    }

    @Test
    @DisplayName("别名歧义：多动作共享同一别名时 LOW + 候选，按 ID 字典序确定性选择")
    void ambiguousAliasIsLowWithCandidates() {
        ExerciseRecord first = record("动作甲", null, List.of("动作甲", "共享别名"));
        ExerciseRecord second = record("动作乙", null, List.of("动作乙", "共享别名"));
        ExerciseMatcher ambiguous = new ExerciseMatcher(List.of(first, second));
        ExerciseResolution resolution = ambiguous.match("共享别名");
        assertTrue(resolution.matched());
        assertEquals(MatchConfidence.LOW, resolution.confidence());
        assertTrue(resolution.needsConfirmation());
        assertEquals(2, resolution.candidates().size());
        String expected = first.exerciseId().compareTo(second.exerciseId()) <= 0
                ? first.exerciseId() : second.exerciseId();
        assertEquals(expected, resolution.exerciseId(), "选择必须确定（ID 字典序）");
        assertTrue(resolution.reasons().stream().anyMatch(reason -> reason.contains("人工确认")));
    }

    @Test
    @DisplayName("版本变式：去掉版本后缀后命中基准动作 MEDIUM")
    void variantSuffixMatchIsMedium() {
        ExerciseResolution resolution = matcher.match("上斜悍马机推胸 版本9");
        assertEquals(MatchConfidence.MEDIUM, resolution.confidence());
        assertEquals(ExerciseIds.builtinId("上斜悍马机推胸"), resolution.exerciseId());
    }

    @Test
    @DisplayName("包含关系近似 MEDIUM；相似度不足返回 unknown + 确定性自定义候选")
    void containmentAndUnknown() {
        ExerciseResolution containment = matcher.match("杠铃卧推X");
        assertEquals(MatchConfidence.MEDIUM, containment.confidence());
        assertEquals(benchId, containment.exerciseId());

        String raw = "完全不存在的神秘动作XYZ";
        ExerciseResolution unknown = matcher.match(raw);
        assertTrue(unknown.unknown());
        assertNull(unknown.exerciseId());
        assertNotNull(unknown.customCandidateId());
        assertEquals(ExerciseIds.customId(raw), unknown.customCandidateId());
        assertEquals(ExerciseIds.customId(raw),
                new ExerciseMatcher(List.of()).match(raw).customCandidateId(),
                "自定义候选 ID 必须跨实例稳定");
        assertFalse(unknown.matched());
    }

    @Test
    @DisplayName("空名称不解析为任何动作，也不伪造自定义 ID")
    void blankNameIsUnknownWithoutCandidate() {
        ExerciseResolution blank = matcher.match("   ");
        assertTrue(blank.unknown());
        assertNull(blank.customCandidateId());
        assertNull(blank.exerciseId());
    }

    @Test
    @DisplayName("同名不同 ID 的候选不会互相覆盖（内置/自定义命名空间隔离）")
    void sameNameDifferentNamespaceKeepsDistinctIds() {
        assertNotEquals(ExerciseIds.builtinId("深蹲"), ExerciseIds.customId("深蹲"));
    }
}
