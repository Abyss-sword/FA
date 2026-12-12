package service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.DatabaseTrainingPlanStorage;
import storage.Database;
import util.StoragePaths;

class AgentConversationStoreTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        Path data = tempDir.resolve("data");
        Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    private static List<AgentConversationStore.Message> messages() {
        return List.of(new AgentConversationStore.Message("user", "问题"),
                new AgentConversationStore.Message("assistant", "回答"));
    }

    @Test
    @DisplayName("稳定计划 id 使用 training_plan.uuid，计划改名后仍可加载")
    void stablePlanIdSurvivesRename() {
        model.TrainingPlan plan = new model.TrainingPlan("旧计划名");
        plan.addExercise(new model.Exercise("卧推", model.MuscleGroup.CHEST,
                model.ExerciseType.WEIGHTED));
        new DatabaseTrainingPlanStorage().savePlanDefinition(plan);
        String stable = AgentConversationStore.stablePlanId("旧计划名");
        assertTrue(stable.startsWith("plan-"), stable);
        assertTrue(AgentConversationStore.fileFor("旧计划名").toString().contains(stable));
        assertTrue(AgentConversationStore.save("旧计划名", "c1", "问题", messages()));
        assertTrue(new DatabaseTrainingPlanStorage().renamePlan("旧计划名", "新计划名"));
        assertEquals(stable, AgentConversationStore.stablePlanId("新计划名"));
        assertEquals(1, AgentConversationStore.list("新计划名").size(),
                "改名后应通过同一稳定 id 读取到对话");
        assertTrue(AgentConversationStore.delete("新计划名", "c1"));
        assertTrue(AgentConversationStore.list("新计划名").isEmpty());
    }

    @Test
    @DisplayName("损坏文件：返回 loadFailed、拒绝覆盖保存且保留原文件")
    void corruptFileIsProtected() throws Exception {
        assertTrue(AgentConversationStore.save("无计划名", "c2", "标题", messages()));
        Path file = AgentConversationStore.fileFor("无计划名");
        Files.writeString(file, "{not-json", java.nio.charset.StandardCharsets.UTF_8);
        AgentConversationStore.Snapshot snapshot = AgentConversationStore.snapshot("无计划名");
        assertTrue(snapshot.loadFailed());
        assertTrue(snapshot.conversations().isEmpty());
        assertFalse(AgentConversationStore.save("无计划名", "c3", "新", messages()),
                "损坏时不得覆盖用户文件");
        assertEquals("{not-json", Files.readString(file), "原损坏文件必须保留");
    }

    @Test
    @DisplayName("旧版按计划名命名的文件可兼容读取")
    void readsLegacyNameFile() throws Exception {
        String planName = "兼容计划";
        Path dir = StoragePaths.dataDir().resolve("ai_chat_agent");
        Files.createDirectories(dir);
        String json = "{\"version\":\"1\",\"conversations\":[{\"id\":\"old\",\"title\":\"旧\","
                + "\"updatedAt\":\"2026-11-30T00:00:00Z\",\"messages\":[{\"role\":\"user\","
                + "\"content\":\"旧消息\"}]}]}";
        Files.writeString(dir.resolve(planName + ".json"), json);
        List<AgentConversationStore.Conversation> loaded = AgentConversationStore.list(planName);
        assertEquals(1, loaded.size());
        assertEquals("旧消息", loaded.get(0).messages().get(0).content());
    }
}