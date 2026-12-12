package service;

import intelligence.JsonText;
import storage.Database;
import util.SimpleJson;
import util.StoragePaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 合并页「AI 分析教练」新对话的本地持久化（JSON，按稳定计划 id 分文件）。
 *
 * <p>只保存用户/助手文本消息与标题；不写回旧 AiChatStore。删除只提供显式 delete 调用
 * （UI 必须由用户确认），没有自动清理/过期策略。</p>
 *
 * <p>文件名为稳定计划 id（training_plan.uuid 优先，缺失时回退到计划名），计划改名后仍能加载；
 * 旧版以计划名命名的文件在读取时兼容，后续保存写入稳定文件。读取损坏返回 {@link Snapshot#loadFailed()}，
 * 不静默覆盖用户数据。</p>
 */
public final class AgentConversationStore {

    /** 一条消息（role=user/assistant）。 */
    public record Message(String role, String content) {
    }

    /** 一个持久化对话。 */
    public record Conversation(String id, String title, String updatedAt, List<Message> messages) {
    }

    /** 读取快照：文件存在但损坏时 conversations 为空且 loadFailed=true。 */
    public record Snapshot(List<Conversation> conversations, boolean loadFailed) {
        public Snapshot {
            conversations = conversations == null ? List.of() : List.copyOf(conversations);
        }
    }

    private static final String VERSION = "1";

    private AgentConversationStore() {
    }

    private static String safePlan(String planName) {
        String safe = planName == null || planName.isBlank() ? "default" : planName.trim();
        return safe.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    /** 稳定计划 id：优先 training_plan.uuid，回退到安全计划名（包级可见供测试）。 */
    static String stablePlanId(String planName) {
        try (java.sql.Connection connection = Database.getConnection();
             java.sql.PreparedStatement statement = connection.prepareStatement(
                     "SELECT uuid FROM training_plan WHERE name = ?")) {
            statement.setString(1, planName);
            try (java.sql.ResultSet rs = statement.executeQuery()) {
                if (rs.next()) {
                    String uuid = rs.getString(1);
                    if (uuid != null && !uuid.isBlank()) {
                        return "plan-" + uuid.trim();
                    }
                }
            }
        } catch (java.sql.SQLException ignored) {
            // 数据库不可用时退回文件名回退方案，不影响本地对话读取。
        }
        return "name-" + safePlan(planName);
    }

    /** 稳定文件路径（包级可见供测试/备份核对）。 */
    static Path fileFor(String planName) {
        return StoragePaths.dataDir().resolve("ai_chat_agent")
                .resolve(stablePlanId(planName) + ".json");
    }

    /** 旧版以计划名命名的文件（兼容读取，不删除）。 */
    private static Path legacyFileFor(String planName) {
        return StoragePaths.dataDir().resolve("ai_chat_agent").resolve(safePlan(planName) + ".json");
    }

    /** 按更新时间倒序返回全部持久化对话；文件缺失返回空，损坏返回空并标记 loadFailed。 */
    public static List<Conversation> list(String planName) {
        return snapshot(planName).conversations();
    }

    /** 带损坏状态的读取，供 UI 显示“历史文件损坏，未覆盖”的明确反馈。 */
    public static synchronized Snapshot snapshot(String planName) {
        Path stable = fileFor(planName);
        Path legacy = legacyFileFor(planName);
        Path source = Files.isRegularFile(stable) ? stable
                : (Files.isRegularFile(legacy) ? legacy : null);
        if (source == null) {
            return new Snapshot(List.of(), false);
        }
        try {
            String json = Files.readString(source, StandardCharsets.UTF_8);
            List<Conversation> result = parse(json);
            return new Snapshot(result, false);
        } catch (IOException | RuntimeException failure) {
            util.AppLog.warn("读取 AI 教练对话失败（文件保留，不覆盖）：" + failure.getMessage());
            return new Snapshot(List.of(), true);
        }
    }

    private static List<Conversation> parse(String json) {
        Map<String, Object> root = SimpleJson.asObject(SimpleJson.parse(json));
        List<Object> rows = SimpleJson.asArray(root.get("conversations"));
        List<Conversation> result = new ArrayList<>();
        for (Object row : rows) {
            if (!(row instanceof Map<?, ?>)) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) row;
            String id = SimpleJson.string(map, "id");
            String title = SimpleJson.string(map, "title");
            String updatedAt = SimpleJson.string(map, "updatedAt");
            if (id == null || id.isBlank()) {
                continue;
            }
            List<Message> messages = new ArrayList<>();
            for (Object item : SimpleJson.asArray(map.get("messages"))) {
                if (!(item instanceof Map<?, ?>)) {
                    continue;
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> message = (Map<String, Object>) item;
                String content = SimpleJson.string(message, "content");
                if (content != null && !content.isBlank()) {
                    messages.add(new Message(SimpleJson.string(message, "role"), content));
                }
            }
            result.add(new Conversation(id, title == null ? "" : title,
                    updatedAt == null ? "" : updatedAt, messages));
        }
        result.sort(Comparator.comparing(Conversation::updatedAt).reversed());
        return result;
    }

    /** 新增或覆盖保存（按 id 幂等）；返回是否成功写入。 */
    public static synchronized boolean save(String planName, String id, String title,
                                            List<Message> messages) {
        if (id == null || id.isBlank() || messages == null || messages.isEmpty()) {
            return false;
        }
        Snapshot current = snapshot(planName);
        if (current.loadFailed()) {
            util.AppLog.warn("历史文件损坏，拒绝覆盖保存：" + fileFor(planName));
            return false;
        }
        List<Conversation> all = new ArrayList<>(current.conversations());
        List<Message> clean = new ArrayList<>();
        for (Message message : messages) {
            if (message != null && message.content() != null && !message.content().isBlank()) {
                clean.add(message);
            }
        }
        if (clean.isEmpty()) {
            return false;
        }
        String now = Instant.now().toString();
        String effectiveTitle = title == null || title.isBlank() ? titleOf(clean) : title;
        Conversation updated = new Conversation(id, effectiveTitle, now, List.copyOf(clean));
        boolean replaced = false;
        List<Conversation> next = new ArrayList<>();
        for (Conversation conversation : all) {
            if (conversation.id().equals(id)) {
                next.add(updated);
                replaced = true;
            } else {
                next.add(conversation);
            }
        }
        if (!replaced) {
            next.add(updated);
        }
        return write(planName, next);
    }

    /** 显式删除一个持久化对话；返回是否确实删除。 */
    public static synchronized boolean delete(String planName, String id) {
        if (id == null || id.isBlank()) {
            return false;
        }
        Snapshot current = snapshot(planName);
        if (current.loadFailed()) {
            return false;
        }
        List<Conversation> all = new ArrayList<>(current.conversations());
        boolean removed = all.removeIf(conversation -> conversation.id().equals(id));
        return removed && write(planName, all);
    }

    private static String titleOf(List<Message> messages) {
        for (Message message : messages) {
            if ("user".equals(message.role()) || message.role() == null) {
                String text = message.content().trim();
                return text.length() > 18 ? text.substring(0, 18) + "…" : text;
            }
        }
        String first = messages.get(0).content().trim();
        return first.length() > 18 ? first.substring(0, 18) + "…" : first;
    }

    private static boolean write(String planName, List<Conversation> conversations) {
        Path file = fileFor(planName);
        try {
            Files.createDirectories(file.getParent());
            StringBuilder json = new StringBuilder("{\"version\":");
            json.append(JsonText.quote(VERSION)).append(",\"conversations\":[");
            boolean first = true;
            for (Conversation conversation : conversations) {
                if (!first) {
                    json.append(',');
                }
                first = false;
                json.append(JsonText.object()
                        .string("id", conversation.id())
                        .string("title", conversation.title())
                        .string("updatedAt", conversation.updatedAt())
                        .field("messages", messagesJson(conversation.messages()))
                        .build());
            }
            json.append("]}");
            Path temp = file.resolveSibling(file.getFileName() + ".tmp-" + System.nanoTime());
            Files.writeString(temp, json.toString(), StandardCharsets.UTF_8);
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException fallback) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException failure) {
            util.AppLog.warn("保存 AI 教练对话失败：" + failure.getMessage());
            return false;
        }
    }

    private static String messagesJson(List<Message> messages) {
        StringBuilder json = new StringBuilder("[");
        boolean first = true;
        for (Message message : messages) {
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append(JsonText.object()
                    .string("role", message.role())
                    .string("content", message.content())
                    .build());
        }
        return json.append(']').toString();
    }
}
