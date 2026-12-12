package service;

import storage.Database;
import util.StoragePaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * AI 对话记录：按计划保存到 SQLite（ai_conversation / ai_message）。
 * 旧版 ai_chat/*.log 首次读取时自动迁移，保留旧文件为 .migrated。
 */
public final class AiChatStore {

    public record Message(String role, String content) {
    }

    public record Conversation(String id, String title, LocalDateTime updatedAt) {
    }

    private static final DateTimeFormatter ID_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS");
    private static final Set<String> MIGRATED = ConcurrentHashMap.newKeySet();

    private AiChatStore() {
    }

    private static String safePlan(String planName) {
        String safe = planName == null || planName.isBlank() ? "default" : planName.trim();
        return safe.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    private static Path dirFor(String planName) {
        return StoragePaths.dataDir().resolve("ai_chat").resolve(safePlan(planName));
    }

    private static Path legacyFileFor(String planName) {
        return StoragePaths.dataDir().resolve("ai_chat").resolve(safePlan(planName) + ".log");
    }

    public static List<Conversation> listConversations(String planName) {
        migrateLegacy(planName);
        List<Conversation> conversations = new ArrayList<>();
        String sql = "SELECT id, conversation_id, title, updated_at FROM ai_conversation "
                + "WHERE plan_name = ? ORDER BY updated_at DESC, id DESC";
        try (java.sql.Connection connection = Database.getConnection();
             java.sql.PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, planName);
            try (java.sql.ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    long pk = rs.getLong("id");
                    String id = rs.getString("conversation_id");
                    String title = rs.getString("title");
                    if (title == null || title.isBlank()) {
                        title = titleOf(loadMessages(pk));
                    }
                    if (title == null || title.isBlank()) {
                        continue;
                    }
                    LocalDateTime updated = parseTimestamp(rs.getString("updated_at"));
                    conversations.add(new Conversation(id, title, updated));
                }
            }
        } catch (java.sql.SQLException e) {
            if (!isMissingTable(e)) {
                util.AppLog.warn("读取 AI 对话列表失败：" + e.getMessage());
            }
        }
        conversations.sort(Comparator.comparing(Conversation::updatedAt).reversed());
        return conversations;
    }

    public static List<Message> loadConversation(String planName, String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return new ArrayList<>();
        }
        Long pk = findConversationPk(planName, conversationId);
        if (pk != null) {
            return loadMessages(pk);
        }
        // 未迁移的旧文件仍可直接读取
        Path file = "legacy".equals(conversationId) ? legacyCanonicalFile(planName)
                : dirFor(planName).resolve(conversationId + ".log");
        return readMessages(file);
    }

    public static void saveConversation(String planName, String conversationId, List<Message> messages) {
        if (conversationId == null || conversationId.isBlank()) {
            return;
        }
        String title = titleOf(messages == null ? List.of() : messages);
        Database.inTransaction(connection -> {
            long pk;
            String select = "SELECT id FROM ai_conversation WHERE plan_name = ? AND conversation_id = ?";
            try (java.sql.PreparedStatement stmt = connection.prepareStatement(select)) {
                stmt.setString(1, planName);
                stmt.setString(2, conversationId);
                try (java.sql.ResultSet rs = stmt.executeQuery()) {
                    pk = rs.next() ? rs.getLong(1) : -1;
                }
            }
            if (pk > 0) {
                try (java.sql.PreparedStatement stmt = connection.prepareStatement(
                        "UPDATE ai_conversation SET title = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?")) {
                    stmt.setString(1, title.isBlank() ? null : title);
                    stmt.setLong(2, pk);
                    stmt.executeUpdate();
                }
            } else {
                try (java.sql.PreparedStatement stmt = connection.prepareStatement(
                        "INSERT INTO ai_conversation (plan_name, conversation_id, title, updated_at) "
                                + "VALUES (?, ?, ?, CURRENT_TIMESTAMP)",
                        java.sql.Statement.RETURN_GENERATED_KEYS)) {
                    stmt.setString(1, planName);
                    stmt.setString(2, conversationId);
                    stmt.setString(3, title.isBlank() ? null : title);
                    stmt.executeUpdate();
                    try (java.sql.ResultSet keys = stmt.getGeneratedKeys()) {
                        if (!keys.next()) {
                            throw new java.sql.SQLException("保存 AI 对话失败：未获得ID");
                        }
                        pk = keys.getLong(1);
                    }
                }
            }
            try (java.sql.PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM ai_message WHERE conversation_pk = ?")) {
                delete.setLong(1, pk);
                delete.executeUpdate();
            }
            try (java.sql.PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO ai_message (conversation_pk, sort_order, role, content) VALUES (?, ?, ?, ?)")) {
                int order = 0;
                for (Message message : messages == null ? List.<Message>of() : messages) {
                    insert.setLong(1, pk);
                    insert.setInt(2, order++);
                    insert.setString(3, message.role());
                    insert.setString(4, message.content());
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            return null;
        }, "保存 AI 对话失败");
    }

    /** 修改会话显示标题。 */
    public static void renameConversation(String planName, String conversationId, String title) {
        if (conversationId == null || conversationId.isBlank()) {
            return;
        }
        Database.inTransaction(connection -> {
            try (java.sql.PreparedStatement stmt = connection.prepareStatement(
                    "UPDATE ai_conversation SET title = ?, updated_at = CURRENT_TIMESTAMP "
                            + "WHERE plan_name = ? AND conversation_id = ?")) {
                String value = title == null || title.isBlank() ? null : title.trim();
                stmt.setString(1, value);
                stmt.setString(2, planName);
                stmt.setString(3, conversationId);
                stmt.executeUpdate();
            }
            return null;
        }, "重命名 AI 对话失败");
    }

    public static void deleteConversation(String planName, String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return;
        }
        Database.inTransaction(connection -> {
            Long pk = null;
            try (java.sql.PreparedStatement select = connection.prepareStatement(
                    "SELECT id FROM ai_conversation WHERE plan_name = ? AND conversation_id = ?")) {
                select.setString(1, planName);
                select.setString(2, conversationId);
                try (java.sql.ResultSet rs = select.executeQuery()) {
                    if (rs.next()) {
                        pk = rs.getLong(1);
                    }
                }
            }
            if (pk != null) {
                try (java.sql.PreparedStatement deleteMessages = connection.prepareStatement(
                        "DELETE FROM ai_message WHERE conversation_pk = ?");
                     java.sql.PreparedStatement deleteConversation = connection.prepareStatement(
                             "DELETE FROM ai_conversation WHERE id = ?")) {
                    deleteMessages.setLong(1, pk);
                    deleteMessages.executeUpdate();
                    deleteConversation.setLong(1, pk);
                    deleteConversation.executeUpdate();
                }
            }
            return null;
        }, "删除 AI 对话失败");
        // 清理可能仍未迁移的旧文件
        try {
            Files.deleteIfExists(existingLegacyOrConversationFile(planName, conversationId));
        } catch (IOException e) {
            util.AppLog.warn("删除旧 AI 对话文件失败：" + e.getMessage());
        }
    }

    public static String newConversationId() {
        return LocalDateTime.now().format(ID_FORMAT);
    }

    // ---------- 兼容旧接口：默认会话（legacy） ----------

    public static List<Message> load(String planName) {
        return loadConversation(planName, "legacy");
    }

    public static void save(String planName, List<Message> messages) {
        saveConversation(planName, "legacy", messages);
    }

    public static void clear(String planName) {
        deleteConversation(planName, "legacy");
    }

    static void resetForTesting() {
        MIGRATED.clear();
    }

    // ---------- 内部 ----------

    private static Long findConversationPk(String planName, String conversationId) {
        try (java.sql.Connection connection = Database.getConnection();
             java.sql.PreparedStatement stmt = connection.prepareStatement(
                     "SELECT id FROM ai_conversation WHERE plan_name = ? AND conversation_id = ?")) {
            stmt.setString(1, planName);
            stmt.setString(2, conversationId);
            try (java.sql.ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return rs.getLong(1);
                }
            }
        } catch (java.sql.SQLException e) {
            if (!isMissingTable(e)) {
                util.AppLog.warn("读取 AI 对话失败：" + e.getMessage());
            }
        }
        return null;
    }

    private static List<Message> loadMessages(long conversationPk) {
        List<Message> messages = new ArrayList<>();
        String sql = "SELECT role, content FROM ai_message WHERE conversation_pk = ? ORDER BY sort_order, id";
        try (java.sql.Connection connection = Database.getConnection();
             java.sql.PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setLong(1, conversationPk);
            try (java.sql.ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    messages.add(new Message(rs.getString("role"), rs.getString("content")));
                }
            }
        } catch (java.sql.SQLException e) {
            if (!isMissingTable(e)) {
                util.AppLog.warn("读取 AI 消息失败：" + e.getMessage());
            }
        }
        return messages;
    }

    /** 旧文件导入：仅在第一次访问某计划且数据库没有该计划对话时执行。 */
    private static synchronized void migrateLegacy(String planName) {
        if (!MIGRATED.add(planName)) {
            return;
        }
        try {
            if (countConversations(planName) > 0) {
                return;
            }
            Path dir = dirFor(planName);
            Path folderLegacy = dir.resolve("legacy.log");
            if (Files.isRegularFile(folderLegacy)) {
                importFile(planName, "legacy", folderLegacy);
            }
            if (Files.isRegularFile(legacyFileFor(planName))) {
                importFile(planName, "legacy", legacyFileFor(planName));
            }
            if (Files.isDirectory(dir)) {
                try (Stream<Path> stream = Files.list(dir)) {
                    stream.filter(Files::isRegularFile)
                            .filter(path -> path.getFileName().toString().endsWith(".log"))
                            .filter(path -> !"legacy.log".equals(path.getFileName().toString()))
                            .forEach(path -> importFile(planName,
                                    path.getFileName().toString().replaceFirst("\\.log$", ""), path));
                }
            }
        } catch (Exception e) {
            util.AppLog.warn("迁移旧 AI 对话失败：" + e.getMessage());
        }
    }

    private static int countConversations(String planName) throws java.sql.SQLException {
        try (java.sql.Connection connection = Database.getConnection();
             java.sql.PreparedStatement stmt = connection.prepareStatement(
                     "SELECT COUNT(*) FROM ai_conversation WHERE plan_name = ?")) {
            stmt.setString(1, planName);
            try (java.sql.ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private static void importFile(String planName, String conversationId, Path file) {
        List<Message> messages = readMessages(file);
        if (messages.isEmpty()) {
            return;
        }
        saveConversation(planName, conversationId, messages);
        try {
            Files.move(file, file.resolveSibling(file.getFileName() + ".migrated"));
        } catch (Exception e) {
            util.AppLog.warn("重命名旧 AI 对话文件失败：" + e.getMessage());
        }
    }

    private static Path legacyCanonicalFile(String planName) {
        Path inDir = dirFor(planName).resolve("legacy.log");
        if (Files.isRegularFile(inDir)) {
            return inDir;
        }
        return legacyFileFor(planName);
    }

    private static Path existingLegacyOrConversationFile(String planName, String conversationId) {
        Path canonical = "legacy".equals(conversationId)
                ? legacyCanonicalFile(planName) : dirFor(planName).resolve(conversationId + ".log");
        return canonical;
    }

    private static List<Message> readMessages(Path file) {
        List<Message> messages = new ArrayList<>();
        if (!Files.exists(file)) {
            return messages;
        }
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                int tab = line.indexOf('\t');
                if (tab <= 0) {
                    continue;
                }
                String role = line.substring(0, tab);
                String content = new String(Base64.getDecoder().decode(line.substring(tab + 1)),
                        StandardCharsets.UTF_8);
                messages.add(new Message(role, content));
            }
        } catch (IOException | IllegalArgumentException e) {
            util.AppLog.warn("读取旧 AI 对话记录失败：" + e.getMessage());
        }
        return messages;
    }

    private static String titleOf(List<Message> messages) {
        for (Message message : messages) {
            if ("user".equals(message.role()) && message.content() != null
                    && !message.content().isBlank()) {
                String firstLine = message.content().lines().findFirst().orElse("").trim();
                return firstLine.length() > 30 ? firstLine.substring(0, 30) + "…" : firstLine;
            }
        }
        return "";
    }

    private static LocalDateTime parseTimestamp(String value) {
        try {
            return value == null ? LocalDateTime.now()
                    : LocalDateTime.parse(value.replace(' ', 'T'));
        } catch (Exception e) {
            return LocalDateTime.now();
        }
    }

    private static boolean isMissingTable(java.sql.SQLException e) {
        return e.getMessage() != null && e.getMessage().contains("no such table");
    }
}
