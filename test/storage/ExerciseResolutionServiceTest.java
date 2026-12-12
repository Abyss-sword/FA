package storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import domain.exercise.ExerciseIds;
import domain.exercise.ExerciseRecord;
import domain.exercise.ExerciseResolution;
import domain.exercise.MatchConfidence;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import service.ExerciseResolutionService;
import util.StoragePaths;

/** EX-01 名称解析服务：归一化/别名/双语/模糊/未知/人工确认（真实临时 SQLite）。 */
class ExerciseResolutionServiceTest {

    @TempDir
    Path tempDir;

    private ExerciseResolutionService service;
    private ExerciseStorage storage;
    private String benchId;

    @BeforeEach
    void setUp() throws Exception {
        Path dataDir = tempDir.resolve("data");
        Files.createDirectories(dataDir);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        storage = new ExerciseStorage();
        service = new ExerciseResolutionService(storage);
        benchId = storage.findByName("杠铃卧推").orElseThrow().exerciseId();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("规范化/大小写/全半角/别名/双语匹配 HIGH")
    void highConfidenceMatches() {
        assertEquals(benchId, service.resolve("杠铃卧推").exerciseId());
        assertEquals(benchId, service.resolve(" 杠铃　卧推 ").exerciseId());
        assertEquals(benchId, service.resolve("Barbell Bench Press").exerciseId());
        assertEquals(benchId, service.resolve("barbell bench press").exerciseId());
        assertEquals(benchId, service.resolve("卧推").exerciseId(), "别名「卧推」应命中杠铃卧推");
        assertEquals(MatchConfidence.HIGH, service.resolve("卧推").confidence());
        assertEquals("引体向上 (辅助)",
                storage.findById(service.resolve("引体向上（辅助）").exerciseId()).orElseThrow().nameZh());
    }

    @Test
    @DisplayName("版本变式/包含关系 MEDIUM；未知动作 unknown + 确定性自定义候选")
    void mediumAndUnknown() {
        ExerciseResolution variant = service.resolve("杠铃卧推 版本9");
        assertEquals(MatchConfidence.MEDIUM, variant.confidence());
        assertEquals(benchId, variant.exerciseId());

        ExerciseResolution containment = service.resolve("杠铃卧推X");
        assertEquals(MatchConfidence.MEDIUM, containment.confidence());

        String raw = "我的神秘自创动作ABC";
        ExerciseResolution unknown = service.resolve(raw);
        assertTrue(unknown.unknown());
        assertFalse(unknown.matched());
        assertNotNull(unknown.customCandidateId());
        assertEquals(ExerciseIds.customId(raw), unknown.customCandidateId());
        assertEquals(ExerciseIds.customId(raw), service.customCandidateId(raw));
        assertNotNull(service.candidates(raw, 5));
    }

    @Test
    @DisplayName("人工确认：把未知写法绑定到目标动作后 HIGH 命中，并写入用户别名")
    void confirmMakesAliasAuthoritative() {
        String raw = "我的专属卧推写法";
        assertTrue(service.resolve(raw).unknown());
        ExerciseResolution confirmed = service.confirm(raw, benchId);
        assertEquals(MatchConfidence.HIGH, confirmed.confidence());
        assertEquals(benchId, confirmed.exerciseId());
        ExerciseResolution resolved = service.resolve(raw);
        assertEquals(benchId, resolved.exerciseId());
        assertEquals(MatchConfidence.HIGH, resolved.confidence());
        assertTrue(storage.aliases(benchId).stream()
                .anyMatch(alias -> raw.equals(alias.alias())));
        assertThrows(IllegalArgumentException.class, () -> service.confirm(raw, "not-a-real-id"));
        assertThrows(IllegalArgumentException.class, () -> service.confirm(" ", benchId));
    }

    @Test
    @DisplayName("人工确认可把原属其它动作的别名移动到目标动作（消除歧义）")
    void confirmMovesAliasBetweenExercises() {
        ExerciseRecord dumbbell = storage.findByName("哑铃卧推").orElseThrow();
        String shared = "卧推";
        assertEquals(benchId, service.resolve(shared).exerciseId());
        service.confirm(shared, dumbbell.exerciseId());
        assertEquals(dumbbell.exerciseId(), service.resolve(shared).exerciseId(),
                "人工确认后别名应归目标动作");
    }
}
