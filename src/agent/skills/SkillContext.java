package agent.skills;

/** Skill 运行上下文（档案/计划；不带连接/Key/路径）。 */
public record SkillContext(String profileId, String planName) {
}