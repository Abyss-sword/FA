package agent.understanding;

import model.Exercise;
import model.TrainingPlan;

/**
 * 动作实体识别：从用户说法里找出训练计划中的目标动作。
 *
 * <p>只认计划里真实存在的动作（含少量中英别名），不做模糊猜测；多个命中时取名字最长的，
 * 避免“卧推”命中“上斜卧推”时选错。找不到返回 null，由调用方决定是否追问。</p>
 */
public final class ExerciseEntityExtractor {

    private ExerciseEntityExtractor() {
    }

    public static String extract(TrainingPlan plan, String message) {
        if (plan == null || message == null || message.isBlank()) {
            return null;
        }
        // 先按动作全名精确包含匹配（最长优先），大小写不敏感，避免模型传 bench press。
        String normalized = message.toLowerCase(java.util.Locale.ROOT);
        String direct = longest(plan, normalized, true);
        return direct != null ? direct : longest(plan, normalized, false);
    }

    private static String longest(TrainingPlan plan, String message, boolean requireFullName) {
        String best = null;
        for (Exercise exercise : plan.getExercises()) {
            String name = exercise == null ? null : exercise.getName();
            if (name == null || name.isBlank()) {
                continue;
            }
            String lowerName = name.toLowerCase(java.util.Locale.ROOT);
            boolean matched = requireFullName ? message.contains(lowerName) : alias(lowerName, message);
            if (!matched) {
                continue;
            }
            if (best == null || name.length() > best.length()) {
                best = name;
            }
        }
        return best;
    }

    private static boolean alias(String name, String message) {
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("bench") && message.contains("卧推")) {
            return true;
        }
        if (lower.contains("squat") && message.contains("深蹲")) {
            return true;
        }
        return lower.contains("row") && (message.contains("划船") || message.contains("弯腰划"));
    }
}
