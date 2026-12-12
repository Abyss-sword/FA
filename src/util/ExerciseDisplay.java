package util;

import model.Exercise;

/**
 * 动作名称显示本地化。
 *
 * <p>默认模板/示例数据里的动作以中文名存储（数据层保持稳定，便于已有记录匹配），
 * 界面展示时把已知的默认动作名映射为当前语言；用户自定义动作名原样显示。
 */
public final class ExerciseDisplay {

    private ExerciseDisplay() {
    }

    /** 返回用于界面显示的动作名（已知默认动作按当前语言翻译，其余原样）。 */
    public static String name(Exercise exercise) {
        if (exercise == null) {
            return "";
        }
        String key = switch (exercise.getName()) {
            case "臂屈伸" -> "exercise.name.triceps.extension";
            case "波比跳" -> "exercise.name.burpee";
            case "侧平举" -> "exercise.name.lateral.raise";
            case "登山者" -> "exercise.name.mountain.climber";
            case "俯卧撑" -> "exercise.name.push.up";
            case "杠铃划船" -> "exercise.name.barbell.row";
            case "高抬腿" -> "exercise.name.high.knees";
            case "弓箭步" -> "exercise.name.lunge";
            case "划船" -> "exercise.name.row";
            case "肩推" -> "exercise.name.shoulder.press";
            case "卷腹" -> "exercise.name.crunch";
            case "开合跳" -> "exercise.name.jumping.jack";
            case "平板支撑" -> "exercise.name.plank";
            case "深蹲" -> "exercise.name.squat";
            case "双杠臂屈伸" -> "exercise.name.dips";
            case "提踵" -> "exercise.name.calf.raise";
            case "推举" -> "exercise.name.overhead.press";
            case "腿举" -> "exercise.name.leg.press";
            case "腿弯举" -> "exercise.name.leg.curl";
            case "弯举" -> "exercise.name.biceps.curl";
            case "卧推" -> "exercise.name.bench.press";
            case "引体向上" -> "exercise.name.pull.up";
            case "硬拉" -> "exercise.name.deadlift";
            case "自重深蹲" -> "exercise.name.bodyweight.squat";
            default -> null;
        };
        if (key == null) {
            return exercise.getName();
        }
        String translated = LanguageManager.getInstance().getString(key);
        return translated == null || translated.equals(key) ? exercise.getName() : translated;
    }
}
