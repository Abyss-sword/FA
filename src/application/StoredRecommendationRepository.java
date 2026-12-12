package application;

import intelligence.Recommendation;
import intelligence.RecommendationRepository;
import intelligence.RecommendationStatus;
import storage.RecommendationStorage;
import util.SimpleJson;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 建议仓储适配：把 intelligence.RecommendationRepository 端口落到 v8 recommendation 表。
 *
 * <p>payload_json 保存完整 Recommendation 信封（含证据与版本），status 列冗余便于索引查询；
 * 状态变更时同步重写 payload_json，保证按状态读取时状态一致。
 */
public final class StoredRecommendationRepository implements RecommendationRepository {

    private final RecommendationStorage storage;

    public StoredRecommendationRepository() {
        this(new RecommendationStorage());
    }

    public StoredRecommendationRepository(RecommendationStorage storage) {
        this.storage = storage == null ? new RecommendationStorage() : storage;
    }

    @Override
    public void save(Recommendation recommendation) {
        if (recommendation == null) {
            throw new IllegalArgumentException("建议不能为空");
        }
        Recommendation withId = recommendation.id() == null || recommendation.id().isBlank()
                ? recommendation.withId(UUID.randomUUID().toString()) : recommendation;
        save(withId, null);
    }

    /** 保存并可选关联提案 id（M2 提案闭环使用，id 由调用方生成后才能挂钩）。 */
    public void save(Recommendation recommendation, String proposalId) {
        Recommendation withId = recommendation.id() == null || recommendation.id().isBlank()
                ? recommendation.withId(UUID.randomUUID().toString()) : recommendation;
        String evidenceJson = JsonLite.write(List.copyOf(withId.evidenceRefs()));
        storage.save(new RecommendationStorage.StoredRecommendation(withId.id(), null,
                withId.type().name(), withId.decision(), withId.toJson(), evidenceJson,
                withId.algorithmVersion(), withId.confidenceClass().name(),
                withId.status().name(), withId.generatedAt().toString(),
                withId.expiresAt().toString(), proposalId));
    }

    @Override
    public List<Recommendation> findByStatus(RecommendationStatus status) {
        RecommendationStatus target = status == null ? RecommendationStatus.ACTIVE : status;
        List<Recommendation> result = new ArrayList<>();
        for (RecommendationStorage.StoredRecommendation row : storage.listByStatus(target.name(), 100)) {
            Recommendation parsed = parse(row);
            if (parsed != null) {
                result.add(parsed);
            }
        }
        return result;
    }

    @Override
    public void updateStatus(String id, RecommendationStatus status) {
        RecommendationStatus target = status == null ? RecommendationStatus.ACTIVE : status;
        for (RecommendationStorage.StoredRecommendation row : storage.listByStatus(
                RecommendationStatus.ACTIVE.name(), 1000)) {
            if (id != null && id.equals(row.id())) {
                Recommendation parsed = parse(row);
                if (parsed != null) {
                    Recommendation updated = parsed.withStatus(target);
                    storage.save(new RecommendationStorage.StoredRecommendation(row.id(), row.profileId(),
                            row.type(), row.decision(), updated.toJson(), row.evidenceJson(),
                            row.algorithmVersion(), row.confidence(), target.name(), row.createdAt(),
                            row.expiresAt(), row.proposalId()));
                    return;
                }
                storage.updateStatus(id, target.name());
                return;
            }
        }
        // 非 ACTIVE 行也要能更新（幂等场景），直接改状态列即可
        storage.updateStatus(id, target.name());
    }

    /** 解析一行 payload_json；坏数据返回 null（不向 UI 抛异常）。 */
    public static Recommendation parse(RecommendationStorage.StoredRecommendation row) {
        if (row == null || row.payloadJson() == null || row.payloadJson().isBlank()) {
            return null;
        }
        try {
            Recommendation parsed = Recommendation.fromJson(row.payloadJson());
            return parsed.id() == null || parsed.id().isBlank() ? parsed.withId(row.id()) : parsed;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** 读取推荐当前关联的提案 id（存储列）。 */
    public String proposalIdOf(String recommendationId) {
        for (RecommendationStorage.StoredRecommendation row : storage.listByStatus(
                RecommendationStatus.ACTIVE.name(), 1000)) {
            if (recommendationId != null && recommendationId.equals(row.id())) {
                return row.proposalId();
            }
        }
        try {
            return storage.find(recommendationId).map(RecommendationStorage.StoredRecommendation::proposalId)
                    .orElse(null);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** 暴露 storage 供协调器按状态读取完整信封。 */
    public RecommendationStorage storage() {
        return storage;
    }
}