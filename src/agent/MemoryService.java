package agent;

import application.DomainError;
import storage.AgentMemoryStorage;
import storage.Database;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Agent 长期记忆服务（§6.7 MEM-01）：用户可查看、纠错、删除的独立记忆存储。
 *
 * <p>纪律：</p>
 * <ul>
 *   <li>记忆与业务事实分离：本服务不写 training/diet/body 表，也不把模型自述当事实；</li>
 *   <li>同一档案 + 类别 + 键唯一；创建冲突必须显式纠错（不静默覆盖）；</li>
 *   <li>更新/删除/复活全部走 revision CAS（失败抛 {@link DomainError#getCode()} CONFLICT）；</li>
 *   <li>删除是软删除（保留行与 revision，便于备份说明与审计），读取默认排除。</li>
 * </ul>
 *
 * <p>置信档用 {@link Confidence} 表达来源强度，不伪造概率。</p>
 */
public final class MemoryService {

    /** 记忆类别（与规范 §6.7 分类一致）。 */
    public enum Category {
        /** 用户档案事实（经验/设备/语言等，敏感字段默认不外发）。 */
        PROFILE,
        /** 目标（增肌优先/目标周期），保留历史版本。 */
        GOAL,
        /** 偏好（器械/动作/时长/计量方式）。 */
        PREFERENCE,
        /** 事件性记忆（周期调整/停训/PR），不重复存原始组数据。 */
        EPISODIC,
        /** 语义性推断（某动作长期趋势），版本化并引用来源。 */
        SEMANTIC,
        /** 过程性规则（某动作适用进阶规则），用户选择与结果反馈。 */
        PROCEDURAL,
        /** 决策记录（建议/接受/拒绝/执行/观察）。 */
        DECISION
    }

    /** 置信档：只表达来源强度。 */
    public enum Confidence {
        /** 用户明确输入或确认。 */
        USER_CONFIRMED,
        /** 规则/本地算法生成，可复核。 */
        RULE_DERIVED,
        /** 模型推断，未经确认时不得当作事实。 */
        INFERRED
    }

    /** 一条记忆。 */
    public record MemoryEntry(String id, String profileId, Category category, String memoryKey,
                              String value, String source, Confidence confidence, String createdAt,
                              String updatedAt, String deletedAt, long revision) {

        /** 是否已软删除。 */
        public boolean deleted() {
            return deletedAt != null && !deletedAt.isBlank();
        }
    }

    /** 一条记忆冲突：同一 memoryKey 在不同类别/来源下存在不同值，需用户确认。 */
    public record MemoryConflict(String memoryKey, List<MemoryEntry> entries) {
        public MemoryConflict {
            entries = entries == null ? List.of() : List.copyOf(entries);
        }
    }

    /** 单个键最大长度。 */
    public static final int MAX_KEY_LENGTH = 200;
    /** 单条记忆值最大长度。 */
    public static final int MAX_VALUE_LENGTH = 4000;

    private final AgentMemoryStorage storage;

    /** 生产构造。 */
    public MemoryService() {
        this(new AgentMemoryStorage());
    }

    /** 测试/替换构造。 */
    public MemoryService(AgentMemoryStorage storage) {
        this.storage = storage == null ? new AgentMemoryStorage() : storage;
    }

    /**
     * 创建一条记忆；同身份已存在（未删除）时抛 CONFLICT，已软删除则复活并 revision+1。
     *
     * @throws DomainError INVALID 参数非法 / CONFLICT 已存在或并发冲突
     */
    public MemoryEntry remember(String profileId, Category category, String memoryKey, String value,
                                String source, Confidence confidence) {
        String pid = normalizeProfile(profileId);
        String key = requireText(memoryKey, "memoryKey", MAX_KEY_LENGTH);
        String text = requireText(value, "value", MAX_VALUE_LENGTH);
        if (category == null) {
            throw new DomainError(DomainError.Code.INVALID, "记忆类别不能为空");
        }
        Confidence level = confidence == null ? Confidence.USER_CONFIRMED : confidence;
        String now = Instant.now().toString();
        Optional<AgentMemoryStorage.StoredMemory> existing =
                storage.findByKey(pid, category.name(), key);
        if (existing.isPresent()) {
            AgentMemoryStorage.StoredMemory row = existing.get();
            if (!row.deleted()) {
                throw new DomainError(DomainError.Code.CONFLICT,
                        "记忆已存在：" + category.name() + "/" + key + "（请使用纠错接口显式修改）");
            }
            boolean resurrected = storage.resurrect(row.id(), row.revision(), text,
                    source == null ? "" : source.trim(), level.name(), now);
            if (!resurrected) {
                throw new DomainError(DomainError.Code.CONFLICT, "记忆复活失败：并发修改冲突");
            }
            return get(row.id()).orElseThrow(() -> new DomainError(DomainError.Code.INTERNAL,
                    "记忆复活后读取失败"));
        }
        String id = UUID.randomUUID().toString();
        storage.insert(new AgentMemoryStorage.StoredMemory(id, pid, category.name(), key, text,
                source == null ? "" : source.trim(), level.name(), now, now, null, 1));
        return get(id).orElseThrow(() -> new DomainError(DomainError.Code.INTERNAL,
                "记忆创建后读取失败"));
    }

    /**
     * 纠错：CAS 更新未删除记忆的 value（来源/置信度保持不变）。
     *
     * @throws DomainError NOT_FOUND 不存在或已删除；CONFLICT revision 不匹配
     */
    public MemoryEntry correct(String id, String value, long expectedRevision) {
        String memoryId = requireId(id);
        String text = requireText(value, "value", MAX_VALUE_LENGTH);
        validateRevision(expectedRevision);
        MemoryEntry existing = get(memoryId)
                .orElseThrow(() -> new DomainError(DomainError.Code.NOT_FOUND, "记忆不存在：" + id));
        if (existing.deleted()) {
            throw new DomainError(DomainError.Code.NOT_FOUND, "记忆已删除，不能纠错：" + id);
        }
        String now = Instant.now().toString();
        if (!storage.updateActiveValue(memoryId, expectedRevision, text, now)) {
            MemoryEntry latest = get(memoryId).orElse(null);
            if (latest == null) {
                throw new DomainError(DomainError.Code.NOT_FOUND, "记忆不存在：" + id);
            }
            if (latest.deleted()) {
                throw new DomainError(DomainError.Code.CONFLICT, "记忆已被删除，不能纠错：" + id);
            }
            throw new DomainError(DomainError.Code.CONFLICT,
                    "记忆版本冲突：期望 revision " + expectedRevision + "，当前 " + latest.revision());
        }
        return get(memoryId).orElseThrow(() -> new DomainError(DomainError.Code.INTERNAL,
                "记忆纠错后读取失败"));
    }

    /**
     * 用户删除记忆（软删除）：CAS 更新 deleted_at 并 revision+1。
     *
     * @throws DomainError NOT_FOUND 不存在；CONFLICT revision 不匹配或已删除
     */
    public boolean delete(String id, long expectedRevision) {
        String memoryId = requireId(id);
        validateRevision(expectedRevision);
        MemoryEntry existing = get(memoryId)
                .orElseThrow(() -> new DomainError(DomainError.Code.NOT_FOUND, "记忆不存在：" + id));
        if (existing.deleted()) {
            return false;
        }
        String now = Instant.now().toString();
        if (!storage.softDelete(memoryId, expectedRevision, now)) {
            throw new DomainError(DomainError.Code.CONFLICT, "记忆版本冲突，未删除：" + id);
        }
        return true;
    }

    /** 按 id 读取（包含软删除行）。 */
    public Optional<MemoryEntry> get(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return storage.find(id.trim()).map(MemoryService::toEntry);
    }

    /** 某档案未删除记忆（更新时间倒序）。 */
    public List<MemoryEntry> listActive(String profileId) {
        return listActive(profileId, 100);
    }

    /** 某档案未删除记忆（更新时间倒序，最多 limit 条）。 */
    /**
     * 结构化检索：按关键词/类别/最低置信度过滤，按置信度与更新时间排序。
     *
     * <p>只返回未删除记忆；关键词匹配 key/value（大小写不敏感）；limit 1..50。</p>
     */
    public List<MemoryEntry> search(String profileId, String query, Category category,
                                    Confidence minConfidence, int limit) {
        String normalizedQuery = query == null ? "" : query.trim().toLowerCase(java.util.Locale.ROOT);
        int effectiveLimit = Math.max(1, Math.min(50, limit));
        List<MemoryEntry> source;
        if (category == null) {
            source = listActive(profileId);
        } else {
            source = listByCategory(profileId, category);
        }
        List<MemoryEntry> result = new ArrayList<>();
        for (MemoryEntry entry : source) {
            if (entry == null || entry.deleted()) {
                continue;
            }
            if (!normalizedQuery.isEmpty()
                    && !entry.memoryKey().toLowerCase(java.util.Locale.ROOT).contains(normalizedQuery)
                    && !entry.value().toLowerCase(java.util.Locale.ROOT).contains(normalizedQuery)) {
                continue;
            }
            if (minConfidence != null && confidenceRank(entry.confidence()) < confidenceRank(minConfidence)) {
                continue;
            }
            result.add(entry);
        }
        result.sort((a, b) -> {
            int byConfidence = Integer.compare(confidenceRank(b.confidence()), confidenceRank(a.confidence()));
            if (byConfidence != 0) {
                return byConfidence;
            }
            return String.valueOf(b.updatedAt()).compareTo(String.valueOf(a.updatedAt()));
        });
        return result.size() <= effectiveLimit ? result : result.subList(0, effectiveLimit);
    }

    /**
     * 冲突检测：同一 memoryKey 在多条未删除记忆中对应不同 value。
     *
     * <p>不自动合并或删除；返回给用户/UI 决定保留哪条（correct/delete 显式操作）。</p>
     */
    public List<MemoryConflict> conflicts(String profileId) {
        Map<String, List<MemoryEntry>> byKey = new java.util.TreeMap<>();
        for (MemoryEntry entry : listAll(profileId, false)) {
            if (entry == null || entry.deleted()) {
                continue;
            }
            byKey.computeIfAbsent(entry.memoryKey(), key -> new ArrayList<>()).add(entry);
        }
        List<MemoryConflict> conflicts = new ArrayList<>();
        for (Map.Entry<String, List<MemoryEntry>> group : byKey.entrySet()) {
            if (group.getValue().size() < 2) {
                continue;
            }
            boolean differs = group.getValue().stream().map(MemoryEntry::value).distinct().count() > 1;
            if (differs) {
                conflicts.add(new MemoryConflict(group.getKey(), group.getValue()));
            }
        }
        return conflicts;
    }

    private static int confidenceRank(Confidence confidence) {
        if (confidence == Confidence.USER_CONFIRMED) {
            return 3;
        }
        if (confidence == Confidence.RULE_DERIVED) {
            return 2;
        }
        return 1;
    }

    public List<MemoryEntry> listActive(String profileId, int limit) {
        return toEntries(storage.list(normalizeProfile(profileId), null, false, Math.max(1, limit)));
    }

    /** 某档案某类别未删除记忆。 */
    public List<MemoryEntry> listByCategory(String profileId, Category category) {
        if (category == null) {
            return List.of();
        }
        return toEntries(storage.list(normalizeProfile(profileId), category.name(), false, 200));
    }

    /** 某档案全部记忆；includeDeleted=true 时含软删除行。 */
    public List<MemoryEntry> listAll(String profileId, boolean includeDeleted) {
        return toEntries(storage.list(normalizeProfile(profileId), null, includeDeleted, 500));
    }

    /** 未删除记忆数量。 */
    public long countActive(String profileId) {
        return storage.countActive(normalizeProfile(profileId));
    }

    private static List<MemoryEntry> toEntries(List<AgentMemoryStorage.StoredMemory> rows) {
        List<MemoryEntry> entries = new ArrayList<>();
        for (AgentMemoryStorage.StoredMemory row : rows) {
            entries.add(toEntry(row));
        }
        return List.copyOf(entries);
    }

    private static MemoryEntry toEntry(AgentMemoryStorage.StoredMemory row) {
        Category category;
        try {
            category = Category.valueOf(row.category());
        } catch (IllegalArgumentException unknown) {
            category = Category.SEMANTIC;
        }
        Confidence confidence;
        try {
            confidence = Confidence.valueOf(row.confidence());
        } catch (IllegalArgumentException unknown) {
            confidence = Confidence.INFERRED;
        }
        return new MemoryEntry(row.id(), row.profileId(), category, row.memoryKey(), row.value(),
                row.source(), confidence, row.createdAt(), row.updatedAt(), row.deletedAt(),
                row.revision());
    }

    private static String normalizeProfile(String profileId) {
        return profileId == null || profileId.isBlank()
                ? Database.DEFAULT_PROFILE_ID : profileId.trim();
    }

    private static String requireId(String id) {
        if (id == null || id.isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, "记忆 id 不能为空");
        }
        return id.trim();
    }

    private static String requireText(String value, String field, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, field + " 不能为空");
        }
        String trimmed = value.trim();
        if (trimmed.length() > maxLength) {
            throw new DomainError(DomainError.Code.INVALID,
                    field + " 超过长度上限 " + maxLength);
        }
        return trimmed;
    }

    private static void validateRevision(long expectedRevision) {
        if (expectedRevision < 1) {
            throw new DomainError(DomainError.Code.INVALID, "expectedRevision 必须 >= 1");
        }
    }
}
