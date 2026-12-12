package service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;
import util.StoragePaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AiChatStoreTest {

    @TempDir
    static Path tempDir;

    @BeforeEach
    void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("chat-data").toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        AiChatStore.resetForTesting();
        try (var connection = Database.getConnection();
             var statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM ai_message");
            statement.executeUpdate("DELETE FROM ai_conversation");
        } catch (Exception ignored) {
            // 表由 Database.initialize 创建
        }
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        AiChatStore.resetForTesting();
    }

    @Test
    void savesAndLoadsUnicodeAndMultilineMessages() {
        List<AiChatStore.Message> messages = List.of(
                new AiChatStore.Message("user", "今天练什么？\n深蹲可以吗"),
                new AiChatStore.Message("assistant", "可以，注意 RPE 8。"));
        AiChatStore.save("对话计划", messages);

        List<AiChatStore.Message> loaded = AiChatStore.load("对话计划");
        assertEquals(2, loaded.size());
        assertEquals("user", loaded.get(0).role());
        assertEquals("今天练什么？\n深蹲可以吗", loaded.get(0).content());
        assertEquals("assistant", loaded.get(1).role());

        AiChatStore.clear("对话计划");
        assertTrue(AiChatStore.load("对话计划").isEmpty());
    }

    @Test
    void emptyPlanProducesEmptyHistory() {
        assertTrue(AiChatStore.load("从未对话").isEmpty());
    }

    @Test
    void legacyConversationFileMigratesToDatabase() throws Exception {
        List<AiChatStore.Message> messages = List.of(
                new AiChatStore.Message("user", "卧推怎么练？"),
                new AiChatStore.Message("assistant", "先练基础力量。"));
        Path dir = StoragePaths.dataDir().resolve("ai_chat").resolve("历史计划");
        Files.createDirectories(dir);
        StringBuilder content = new StringBuilder();
        for (AiChatStore.Message message : messages) {
            content.append(message.role()).append('\t')
                    .append(Base64.getEncoder().encodeToString(
                            message.content().getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                    .append('\n');
        }
        Files.writeString(dir.resolve("legacy.log"), content.toString());

        List<AiChatStore.Conversation> conversations = AiChatStore.listConversations("历史计划");
        assertEquals(1, conversations.size());
        assertEquals("legacy", conversations.get(0).id());
        assertEquals("卧推怎么练？", conversations.get(0).title());
        assertEquals(2, AiChatStore.loadConversation("历史计划", "legacy").size());
        assertTrue(Files.exists(dir.resolve("legacy.log.migrated")));
    }

    @Test
    void listsAndDeletesConversations() {
        AiChatStore.saveConversation("多会话计划", "c1", List.of(
                new AiChatStore.Message("user", "第一个会话"),
                new AiChatStore.Message("assistant", "好的")));
        AiChatStore.saveConversation("多会话计划", "c2", List.of(
                new AiChatStore.Message("user", "第二个会话")));

        List<AiChatStore.Conversation> conversations = AiChatStore.listConversations("多会话计划");
        assertEquals(2, conversations.size());
        assertTrue(conversations.stream().anyMatch(c -> c.id().equals("c1")));

        AiChatStore.renameConversation("多会话计划", "c2", "自定义标题");
        assertTrue(AiChatStore.listConversations("多会话计划").stream()
                .anyMatch(c -> c.id().equals("c2") && "自定义标题".equals(c.title())));

        AiChatStore.deleteConversation("多会话计划", "c1");
        assertEquals(1, AiChatStore.listConversations("多会话计划").size());
    }
}
