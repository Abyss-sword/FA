package storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import domain.exercise.ExerciseRecord;
import domain.exercise.ExerciseTeaching;
import domain.exercise.GuideMatchType;
import intelligence.ExerciseMeta;
import intelligence.TrackingType;
import model.MuscleGroup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.StoragePaths;

/** EX-01 动作库存储与 ExerciseMetaPort 适配（真实临时 SQLite）。 */
class ExerciseStorageTest {

    @TempDir
    Path tempDir;

    private ExerciseStorage storage;

    @BeforeEach
    void setUp() throws Exception {
        Path dataDir = tempDir.resolve("data");
        Files.createDirectories(dataDir);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        storage = new ExerciseStorage();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("按 ID/中文名/英文名/别名查询，非动作返回 empty")
    void findByIdAndName() {
        Optional<ExerciseRecord> bench = storage.findByName("杠铃卧推");
        assertTrue(bench.isPresent());
        assertEquals("WEIGHT_REPS", bench.get().trackingType().name());
        assertEquals("杠铃", bench.get().equipment());
        assertEquals("Barbell Bench Press", bench.get().nameEn());
        assertTrue(bench.get().primaryMuscles().contains(MuscleGroup.CHEST));
        assertTrue(bench.get().secondaryMuscles().contains(MuscleGroup.SHOULDERS));
        assertTrue(bench.get().secondaryMuscles().contains(MuscleGroup.ARMS));
        assertEquals(bench.get().exerciseId(), storage.findById(bench.get().exerciseId())
                .orElseThrow().exerciseId());
        assertEquals(bench.get().exerciseId(), storage.findByName("Barbell Bench Press")
                .orElseThrow().exerciseId());
        assertEquals(bench.get().exerciseId(), storage.findByName("卧推").orElseThrow().exerciseId(),
                "别名应可查询");
        assertTrue(storage.findByName("不存在的动作名").isEmpty());
        assertEquals(1154, storage.all().size());
    }

    @Test
    @DisplayName("多对多肌群、教学映射（EXACT/REUSED/TODO 不得伪造）、搜索与替代动作")
    void musclesTeachingSearchAlternatives() {
        ExerciseRecord plank = storage.findByName("平板支撑").orElseThrow();
        assertEquals(TrackingType.DURATION, plank.trackingType());
        ExerciseTeaching plankTeaching = storage.teaching(plank.exerciseId()).orElseThrow();
        assertEquals(GuideMatchType.EXACT, plankTeaching.matchType());
        assertTrue(plankTeaching.hasGuide());

        ExerciseRecord bench = storage.findByName("杠铃卧推").orElseThrow();
        ExerciseTeaching benchTeaching = storage.teaching(bench.exerciseId()).orElseThrow();
        assertEquals(GuideMatchType.REUSED, benchTeaching.matchType());
        assertEquals("卧推", benchTeaching.guideKey());

        ExerciseRecord todo = storage.findByName("蝴蝶机飞鸟").orElseThrow();
        ExerciseTeaching todoTeaching = storage.teaching(todo.exerciseId()).orElseThrow();
        assertEquals(GuideMatchType.TODO, todoTeaching.matchType());
        assertNull(todoTeaching.guideKey());
        assertFalse(todoTeaching.hasGuide(), "TODO 不得假装有教学");

        List<ExerciseRecord> search = storage.search("卧推", 50);
        assertTrue(search.stream().anyMatch(record -> "杠铃卧推".equals(record.nameZh())));
        assertFalse(storage.search("杠铃卧推", 10).isEmpty());

        List<domain.exercise.ExerciseAlternative> alternatives =
                storage.alternatives(bench.exerciseId());
        assertFalse(alternatives.isEmpty(), "常用动作应有替代候选");
        assertTrue(alternatives.stream().noneMatch(alternative ->
                alternative.alternativeId().equals(bench.exerciseId())));
        for (domain.exercise.ExerciseAlternative alternative : alternatives) {
            assertTrue(storage.findById(alternative.alternativeId()).isPresent(),
                    "替代候选必须指向真实动作：" + alternative.alternativeId());
        }
        assertFalse(storage.alternativeRecords(bench.exerciseId()).isEmpty());
    }

    @Test
    @DisplayName("ExerciseMetaPort 适配：多对多主/辅肌群、trackingType、器械未知归一")
    void metaPortAdaptsToIntelligence() {
        ExerciseRecord benchRecord = storage.findByName("杠铃卧推").orElseThrow();
        ExerciseMeta bench = storage.metaPort().find("杠铃卧推").orElseThrow();
        assertEquals(TrackingType.WEIGHT_REPS, bench.trackingType());
        assertEquals("杠铃", bench.equipment());
        assertTrue(bench.primaryMuscles().contains(MuscleGroup.CHEST));
        assertTrue(bench.secondaryMuscles().contains(MuscleGroup.SHOULDERS));
        assertTrue(bench.trackingType().supportsLoadKg(),
                "负重动作才可按 weightKg×reps 统计");

        ExerciseMeta plank = storage.metaPort().find("平板支撑").orElseThrow();
        assertEquals(TrackingType.DURATION, plank.trackingType());
        assertFalse(plank.trackingType().supportsLoadKg(), "平板支撑不能套重量×次数口径");

        assertTrue(storage.metaPort().find("根本不存在的动作").isEmpty(),
                "未知动作不伪造默认肌群/器械");

        ExerciseMeta byId = storage.metaById(benchRecord.exerciseId()).orElseThrow();
        assertEquals(bench.trackingType(), byId.trackingType());
        assertEquals(bench.primaryMuscles(), byId.primaryMuscles());
    }

    @Test
    @DisplayName("用户自定义动作：确定性 ID、原名别名、人工校正别名后查询生效")
    void customExerciseAndManualAlias() {
        ExerciseRecord custom = storage.registerCustom("我的自创动作");
        assertEquals("USER", custom.source().name());
        assertTrue(custom.customFlag());
        assertEquals(TrackingType.CUSTOM, custom.trackingType());
        assertTrue(custom.nameZh().equals("我的自创动作"));
        assertTrue(storage.findByName("我的自创动作").isPresent());
        assertEquals(custom.exerciseId(), storage.registerCustom(" 我的自创动作 ").exerciseId(),
                "同名自定义动作应复用同一确定性 ID");

        ExerciseRecord bench = storage.findByName("杠铃卧推").orElseThrow();
        storage.addAlias(bench.exerciseId(), "我的卧推", domain.exercise.AliasSource.USER, 1.0);
        assertEquals(bench.exerciseId(), storage.findByName("我的卧推").orElseThrow().exerciseId());
        assertTrue(storage.aliases(bench.exerciseId()).stream()
                .anyMatch(alias -> "我的卧推".equals(alias.alias())));
        assertEquals("CHEST", storage.metaPort().find("我的卧推").orElseThrow()
                .primaryMuscles().get(0).name());
    }
}
