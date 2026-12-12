package domain.exercise;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import intelligence.TrackingType;
import model.ExerciseType;
import model.MuscleGroup;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** EX-01 稳定 ID / 归一化 / 追踪类型与动作模式启发式（纯领域，无数据库）。 */
class ExerciseIdsTest {

    @Test
    @DisplayName("内置 ID：确定性 UUID v3，同名不同写法得到同一 ID，非随机")
    void builtinIdIsDeterministicAndStable() {
        String id = ExerciseIds.builtinId("杠铃卧推");
        assertEquals(id, ExerciseIds.builtinId("杠铃卧推"));
        assertEquals(id, ExerciseIds.builtinId(" 杠铃卧推 "), "首尾空白应被归一");
        // 内部空白属于不同写法，由 matchKey/别名解析处理；稳定 ID 只对同一规范名稳定，
        // 不把“杠铃卧推”与“杠铃 卧推”当成同一规范名（避免与真实变式名冲突）。
        assertEquals(ExerciseIds.matchKey("杠铃卧推"), ExerciseIds.matchKey("杠铃 卧推"));
        assertEquals(3, UUID.fromString(id).version(), "应为基于名称的 UUID v3");
        String expected = UUID.nameUUIDFromBytes(("FitnessAnalyzer:exercise:"
                + ExerciseIds.normalizeName("杠铃卧推")).getBytes(StandardCharsets.UTF_8))
                .toString();
        assertEquals(expected, id, "命名空间与归一化规则必须稳定（跨机器/重复迁移一致）");
        assertNotEquals(id, ExerciseIds.builtinId("哑铃卧推"));
        assertTrue(ExerciseIds.isDeterministic(id));
    }

    @Test
    @DisplayName("自定义 ID：与内置命名空间隔离，未知动作同一名称稳定")
    void customIdUsesSeparateNamespace() {
        String custom = ExerciseIds.customId("我的神秘动作");
        assertEquals(custom, ExerciseIds.customId(" 我的神秘动作 "));
        assertNotEquals(custom, ExerciseIds.builtinId("我的神秘动作"));
        assertEquals(3, UUID.fromString(custom).version());
        assertTrue(ExerciseIds.isDeterministic(custom));
    }

    @Test
    @DisplayName("匹配键：全半角/空白/标点/英文大小写归一，但不同动作不被合并")
    void matchKeyNormalizesButKeepsDistinctNames() {
        assertEquals(ExerciseIds.matchKey("引体向上 (辅助)"),
                ExerciseIds.matchKey("引体向上（辅助）"));
        assertEquals(ExerciseIds.matchKey("TRX-水平划船"),
                ExerciseIds.matchKey("trx 水平划船"));
        assertEquals("杠铃卧推", ExerciseIds.matchKey("（杠铃）卧推"));
        assertNotEquals(ExerciseIds.matchKey("杠铃卧推"), ExerciseIds.matchKey("哑铃卧推"));
        assertNotEquals(ExerciseIds.matchKey("上斜悍马机推胸 (版本2)"),
                ExerciseIds.matchKey("上斜悍马机推胸"));
    }

    @Test
    @DisplayName("变式基准名：版本 N / vN / _变式 / 末尾序号可剥离")
    void variantBaseNameStripsKnownSuffixes() {
        assertEquals("上斜悍马机推胸", ExerciseIds.variantBaseName("上斜悍马机推胸 (版本2)"));
        assertEquals("器械推胸", ExerciseIds.variantBaseName("器械推胸（版本2）"));
        assertEquals("哑铃单腿提踵", ExerciseIds.variantBaseName("哑铃单腿提踵_变式"));
        assertEquals("连动式仰卧腿举", ExerciseIds.variantBaseName("连动式仰卧腿举_版本2"));
        assertEquals("上斜悍马机推胸", ExerciseIds.variantBaseName("上斜悍马机推胸 2"));
        assertEquals(ExerciseIds.normalizeName("杠铃卧推"),
                ExerciseIds.variantBaseName("杠铃卧推"), "普通名称不应被修改");
    }

    @Test
    @DisplayName("追踪类型启发式：负重/自重/拉伸/有氧/等长/辅助/未知")
    void inferTrackingType() {
        assertEquals(TrackingType.WEIGHT_REPS, ExerciseIds.inferTracking(ExerciseType.WEIGHTED,
                MuscleGroup.CHEST, "杠铃", "杠铃卧推").trackingType());
        assertEquals(TrackingType.BODYWEIGHT_REPS, ExerciseIds.inferTracking(ExerciseType.BODYWEIGHT,
                MuscleGroup.CHEST, "自重", "俯卧撑").trackingType());
        assertEquals(TrackingType.DURATION, ExerciseIds.inferTracking(ExerciseType.BODYWEIGHT,
                MuscleGroup.CORE, "自重", "平板支撑").trackingType());
        assertEquals(TrackingType.DISTANCE_TIME, ExerciseIds.inferTracking(ExerciseType.BODYWEIGHT,
                MuscleGroup.CARDIO, "自重", "跑步（有氧）").trackingType());
        assertEquals(TrackingType.ASSISTED_REPS, ExerciseIds.inferTracking(ExerciseType.BODYWEIGHT,
                MuscleGroup.BACK, "自重", "引体向上 (辅助)").trackingType());
        assertEquals(TrackingType.DURATION, ExerciseIds.inferTracking(ExerciseType.BODYWEIGHT,
                MuscleGroup.CORE, "自重", "开合跳-Tabata").trackingType());
        assertEquals(TrackingType.ISOMETRIC, ExerciseIds.inferTracking(ExerciseType.BODYWEIGHT,
                MuscleGroup.LEGS, "自重", "靠墙静蹲").trackingType());
        assertEquals(TrackingType.DURATION, ExerciseIds.inferTracking(ExerciseType.WEIGHTED,
                MuscleGroup.STRETCH, "绳索", "站姿腘绳肌与小腿拉伸").trackingType());
        assertEquals(TrackingType.CUSTOM, ExerciseIds.inferTracking(null,
                MuscleGroup.OTHERS, null, "神秘动作").trackingType());
        assertTrue(ExerciseIds.inferTracking(ExerciseType.WEIGHTED, MuscleGroup.CHEST,
                "杠铃", "杠铃卧推").reason().contains("负重"));
    }

    @Test
    @DisplayName("动作模式启发式：深蹲/卧推/硬拉/引体/侧平举/平板/拉伸，未知为 null")
    void inferMovementPattern() {
        assertEquals(MovementPattern.SQUAT, ExerciseIds.inferMovementPattern(MuscleGroup.LEGS,
                "杠铃深蹲"));
        assertEquals(MovementPattern.HORIZONTAL_PUSH, ExerciseIds.inferMovementPattern(
                MuscleGroup.CHEST, "杠铃卧推"));
        assertEquals(MovementPattern.HINGE, ExerciseIds.inferMovementPattern(MuscleGroup.BACK,
                "硬拉"));
        assertEquals(MovementPattern.VERTICAL_PULL, ExerciseIds.inferMovementPattern(
                MuscleGroup.BACK, "引体向上"));
        assertEquals(MovementPattern.ISOLATION, ExerciseIds.inferMovementPattern(
                MuscleGroup.SHOULDERS, "侧平举"));
        assertEquals(MovementPattern.CORE, ExerciseIds.inferMovementPattern(MuscleGroup.CORE,
                "平板支撑"));
        assertEquals(MovementPattern.MOBILITY, ExerciseIds.inferMovementPattern(MuscleGroup.STRETCH,
                "腘绳肌拉伸"));
        assertEquals(MovementPattern.LUNGE, ExerciseIds.inferMovementPattern(MuscleGroup.LEGS,
                "哑铃保加利亚蹲"));
        assertNull(ExerciseIds.inferMovementPattern(MuscleGroup.OTHERS, "神秘动作"));
    }
}
