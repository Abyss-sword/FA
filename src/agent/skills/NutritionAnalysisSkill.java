package agent.skills;

import agent.AgentToolContext;
import agent.AgentTools;
import agent.ToolResult;
import util.SimpleJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 营养分析 Skill：复用 ALG-04 动态营养评估，数据不足时明确标注。 */
public final class NutritionAnalysisSkill implements FitnessSkill {

    @Override public String id() { return "nutrition_analysis"; }

    @Override public String version() { return "FA-SKILL-NUTRITION-1"; }

    @Override
    public SkillResult run(SkillContext context, Map<String, Object> args) {
        ToolResult result = new AgentTools().nutritionTargets(
                new AgentToolContext(context.profileId(), context.planName()), "{}");
        Map<String, Object> payload = SimpleJson.asObject(SimpleJson.parse(result.payloadJson()));
        List<String> evidence = new ArrayList<>();
        for (Object item : SimpleJson.asArray(payload.get("evidenceRefs"))) {
            if (item instanceof String text) {
                evidence.add(text);
            }
        }
        String algorithm = SimpleJson.string(payload, "algorithmVersion");
        String completeness = SimpleJson.string(payload, "dataCompleteness");
        return new SkillResult(id(), version(), result.payloadJson(), evidence,
                algorithm == null ? "ALG-04" : algorithm,
                completeness == null ? "INSUFFICIENT" : completeness);
    }
}