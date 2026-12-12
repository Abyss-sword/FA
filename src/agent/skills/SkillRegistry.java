package agent.skills;

import java.util.List;
import java.util.Map;

/** 版本化 Fitness Skills 注册表（训练规划/渐进超负荷/营养分析/周期复盘）。 */
public final class SkillRegistry {

    private final List<FitnessSkill> skills;

    public SkillRegistry() {
        this.skills = List.of(new TrainingPlanningSkill(), new ProgressiveOverloadSkill(),
                new NutritionAnalysisSkill(), new CycleReviewSkill());
    }

    public List<FitnessSkill> skills() {
        return skills;
    }

    /** 按 id 执行；未知 skill 抛 IllegalArgumentException（上层转 INVALID_ARGUMENT）。 */
    public SkillResult run(String skillId, SkillContext context, Map<String, Object> args) {
        String id = skillId == null ? "" : skillId.trim();
        for (FitnessSkill skill : skills) {
            if (skill.id().equals(id)) {
                return skill.run(context == null ? new SkillContext(null, null) : context,
                        args == null ? Map.of() : args);
            }
        }
        throw new IllegalArgumentException("未知 Fitness Skill：" + id);
    }

    public String describeJson() {
        StringBuilder json = new StringBuilder("[");
        boolean first = true;
        for (FitnessSkill skill : skills) {
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append(intelligence.JsonText.object()
                    .string("id", skill.id())
                    .string("version", skill.version())
                    .build());
        }
        return json.append(']').toString();
    }
}