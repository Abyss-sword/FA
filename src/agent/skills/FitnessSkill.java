package agent.skills;

import java.util.Map;

/** 版本化 Fitness Skill：确定性、可测试、只读；写操作仍必须走提案+用户确认。 */
public interface FitnessSkill {

    String id();

    String version();

    SkillResult run(SkillContext context, Map<String, Object> args);
}