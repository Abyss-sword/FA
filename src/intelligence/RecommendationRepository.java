package intelligence;

import java.util.List;

/**
 * 建议持久化端口：本包不写数据库；由后续 storage（M2 DB-01）实现。
 */
public interface RecommendationRepository {

    /** 保存（新增）建议；id 由实现分配。 */
    void save(Recommendation recommendation);

    /** 按状态查询（如 ACTIVE），实现需按生成时间倒序返回。 */
    List<Recommendation> findByStatus(RecommendationStatus status);

    /** 更新状态（确认/拒绝/过期）；id 不存在时由实现决定抛错或忽略。 */
    void updateStatus(String id, RecommendationStatus status);
}
