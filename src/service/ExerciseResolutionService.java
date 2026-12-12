package service;

import java.util.List;
import java.util.Optional;

import domain.exercise.AliasSource;
import domain.exercise.ExerciseIds;
import domain.exercise.ExerciseMatcher;
import domain.exercise.ExerciseRecord;
import domain.exercise.ExerciseResolution;
import domain.exercise.MatchConfidence;
import storage.ExerciseStorage;

/**
 * 动作名称解析服务（M2 EX-01）：归一化/别名/双语/模糊匹配 + 人工确认。
 *
 * <p>返回 {@link ExerciseResolution}：</p>
 * <ul>
 *   <li>HIGH：规范名/英文名/唯一别名命中，可直接采用；</li>
 *   <li>MEDIUM：版本后缀/包含关系/高相似度，可自动采用但建议提示；</li>
 *   <li>LOW：别名歧义或低相似度，需要人工确认；</li>
 *   <li>unknown：不静默分配内置 ID，给出确定性自定义候选与相似动作列表。</li>
 * </ul>
 *
 * <p>确认后调用 {@link #confirm(String, String)} 把原名称写成该动作的用户别名，
 * 后续相同写法即可 HIGH 命中。</p>
 */
public final class ExerciseResolutionService {

    private final ExerciseStorage storage;
    private volatile ExerciseMatcher matcher;

    public ExerciseResolutionService() {
        this(new ExerciseStorage());
    }

    public ExerciseResolutionService(ExerciseStorage storage) {
        this.storage = storage == null ? new ExerciseStorage() : storage;
    }

    /** 解析动作名称；永不返回 null。 */
    public ExerciseResolution resolve(String rawName) {
        return matcher().match(rawName);
    }

    /** 模糊候选（用于 UI 手动确认）；无候选返回空列表。 */
    public List<ExerciseResolution.Candidate> candidates(String rawName, int limit) {
        ExerciseResolution resolution = resolve(rawName);
        if (resolution.candidates().isEmpty() || limit <= 0) {
            return resolution.candidates();
        }
        int safeLimit = Math.min(limit, resolution.candidates().size());
        return resolution.candidates().subList(0, safeLimit);
    }

    /**
     * 人工确认：把 rawName 作为该动作的用户别名写入并刷新缓存，之后相同写法 HIGH 命中。
     *
     * @throws IllegalArgumentException 动作不存在或名称为空
     */
    public ExerciseResolution confirm(String rawName, String exerciseId) {
        if (rawName == null || rawName.isBlank()) {
            throw new IllegalArgumentException("动作名称不能为空");
        }
        if (exerciseId == null || exerciseId.isBlank()) {
            throw new IllegalArgumentException("exerciseId 不能为空");
        }
        Optional<ExerciseRecord> record = storage.findById(exerciseId);
        if (record.isEmpty()) {
            throw new IllegalArgumentException("动作不存在：" + exerciseId);
        }
        storage.addAlias(exerciseId, rawName, AliasSource.USER, 1.0);
        reload();
        return new ExerciseResolution(exerciseId, MatchConfidence.HIGH,
                List.of("已人工确认：「" + rawName.trim() + "」→ " + record.get().nameZh()),
                rawName.trim(), false, null, List.of());
    }

    /** 重新加载动作库并重建匹配索引（迁移/编辑后调用）。 */
    public void reload() {
        matcher = null;
    }

    /** 按 ID 取动作记录。 */
    public Optional<ExerciseRecord> findById(String exerciseId) {
        return storage.findById(exerciseId);
    }

    /** 未知名称的确定性自定义 ID 候选（不落库；落库由 storage.registerCustom 负责）。 */
    public String customCandidateId(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            throw new IllegalArgumentException("动作名称不能为空");
        }
        return ExerciseIds.customId(rawName);
    }

    private ExerciseMatcher matcher() {
        ExerciseMatcher current = matcher;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (matcher == null) {
                matcher = new ExerciseMatcher(storage.all());
            }
            return matcher;
        }
    }
}
