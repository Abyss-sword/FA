package ui.workout;

import java.util.Optional;

/**
 * 专注训练草稿的持久化端口（M1-06）。
 *
 * <p>把 UI 与具体存储实现解耦：专注训练视图只依赖本接口，由 {@code MainView} 用
 * {@code application.TrainingApplicationService}（workout_session_draft 表）或临时内存实现适配。
 * 实现方自行处理 I/O 异常，不应向视图抛受检异常。
 */
public interface DraftStore {

    /**
     * 保存一份草稿（同一 key 覆盖写）。
     *
     * @param key     草稿键，规则为 {@code focus:计划名:日期}
     * @param payload 草稿 JSON
     */
    void save(String key, String payload);

    /**
     * 读取草稿；不存在时返回 {@link Optional#empty()}。
     *
     * @param key 草稿键
     */
    Optional<String> load(String key);

    /**
     * 删除草稿；不存在时静默返回。
     *
     * @param key 草稿键
     */
    void clear(String key);
}
