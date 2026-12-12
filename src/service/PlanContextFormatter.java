package service;

import model.Exercise;
import model.TrainingPlan;
import model.TrainingSet;

/**
 * 把用户编辑的训练计划写成 AI 上下文。包含已保存的组数、次数、重量、RPE、RIR 和休息。
 */
public final class PlanContextFormatter {

    private PlanContextFormatter() {
    }

    public static String formatExercises(TrainingPlan plan) {
        StringBuilder sb = new StringBuilder();
        if (plan == null || plan.getExercises().isEmpty()) {
            return sb.toString();
        }
        int count = 0;
        for (Exercise exercise : plan.getExercises()) {
            if (count++ >= 40) {
                break;
            }
            sb.append("  - ").append(exercise.getName()).append(" (")
                    .append(exercise.getMuscleGroup().getDescription()).append(", ")
                    .append(exercise.getExerciseType().getDescription()).append(")");
            java.util.List<TrainingSet> sets = plan.getPlannedSets(exercise.getName());
            if (sets.isEmpty()) {
                sb.append(" 计划组: 未设置\n");
                continue;
            }
            sb.append(" 计划组:");
            for (TrainingSet set : sets) {
                sb.append(' ');
                if (set.isWarmup()) {
                    sb.append("热身");
                }
                if (set.isFailed()) {
                    sb.append("失败");
                }
                sb.append(trim(set.getWeight())).append("kgx").append(set.getReps());
                if (set.getRpe() != null) {
                    sb.append(" RPE").append(trim(set.getRpe()));
                }
                if (set.getRir() != null) {
                    sb.append(" RIR").append(trim(set.getRir()));
                }
                if (set.getRestSeconds() > 0) {
                    sb.append(" 休息").append(set.getRestSeconds()).append("秒");
                }
                sb.append(';');
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private static String trim(double value) {
        if (Math.abs(value - Math.rint(value)) < 1e-9) {
            return String.valueOf((long) Math.rint(value));
        }
        return String.format(java.util.Locale.ROOT, "%.1f", value);
    }
}
