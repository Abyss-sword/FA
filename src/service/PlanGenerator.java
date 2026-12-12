package service;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import util.LanguageManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 计划生成器：按目标 / 每周天数 / 经验水平生成一周训练安排（预览 + 应用动作）。
 */
public final class PlanGenerator {

    public enum Goal { MUSCLE_GAIN, FAT_LOSS, STRENGTH }

    public enum Experience { BEGINNER, INTERMEDIATE }

    public record PlanExercise(String name, MuscleGroup muscleGroup, ExerciseType type,
                               int sets, int reps, double rpe) {
    }

    public record Day(int index, String focus, List<PlanExercise> exercises) {
    }

    public record Week(Goal goal, int daysPerWeek, Experience experience, List<Day> days) {
    }

    private static final Map<MuscleGroup, List<String[]>> DEFAULTS = new LinkedHashMap<>();

    static {
        DEFAULTS.put(MuscleGroup.LEGS, List.of(
                new String[]{"深蹲", "WEIGHTED"}, new String[]{"腿举", "WEIGHTED"},
                new String[]{"提踵", "WEIGHTED"}, new String[]{"弓箭步", "WEIGHTED"}));
        DEFAULTS.put(MuscleGroup.CHEST, List.of(
                new String[]{"卧推", "WEIGHTED"}, new String[]{"俯卧撑", "BODYWEIGHT"},
                new String[]{"双杠臂屈伸", "BODYWEIGHT"}));
        DEFAULTS.put(MuscleGroup.BACK, List.of(
                new String[]{"硬拉", "WEIGHTED"}, new String[]{"划船", "WEIGHTED"},
                new String[]{"引体向上", "BODYWEIGHT"}));
        DEFAULTS.put(MuscleGroup.SHOULDERS, List.of(
                new String[]{"推举", "WEIGHTED"}, new String[]{"侧平举", "WEIGHTED"}));
        DEFAULTS.put(MuscleGroup.ARMS, List.of(
                new String[]{"弯举", "WEIGHTED"}, new String[]{"臂屈伸", "WEIGHTED"}));
        DEFAULTS.put(MuscleGroup.CORE, List.of(
                new String[]{"卷腹", "BODYWEIGHT"}, new String[]{"平板支撑", "BODYWEIGHT"}));
    }

    private PlanGenerator() {
    }

    /** 生成一周安排。 */
    public static Week generate(TrainingPlan plan, Goal goal, int daysPerWeek, Experience experience) {
        List<String> focuses = focusesFor(daysPerWeek);
        Map<MuscleGroup, List<Exercise>> library = library(plan);
        List<Day> days = new ArrayList<>();
        int offset = 0;
        for (int i = 0; i < focuses.size(); i++) {
            String focus = focuses.get(i);
            List<MuscleGroup> groups = groupsFor(focus);
            List<PlanExercise> exercises = new ArrayList<>();
            int index = 0;
            for (MuscleGroup group : groups) {
                List<Exercise> pool = library.getOrDefault(group, List.of());
                if (pool.isEmpty()) {
                    for (String[] fallback : DEFAULTS.getOrDefault(group, List.of())) {
                        for (int pick = 0; pick < 1 && exercises.size() < 5; pick++) {
                            exercises.add(new PlanExercise(fallback[0], group,
                                    "BODYWEIGHT".equals(fallback[1]) ? ExerciseType.BODYWEIGHT : ExerciseType.WEIGHTED,
                                    setsFor(goal, experience), repsFor(goal), rpeFor(goal)));
                        }
                    }
                    continue;
                }
                Exercise exercise = pool.get((offset + index) % pool.size());
                exercises.add(new PlanExercise(exercise.getName(), group, exercise.getExerciseType(),
                        setsFor(goal, experience), repsFor(goal), rpeFor(goal)));
                index++;
            }
            offset++;
            days.add(new Day(i + 1, focus, exercises));
        }
        return new Week(goal, days.size(), experience, days);
    }

    private static List<String> focusesFor(int daysPerWeek) {
        return switch (Math.max(1, Math.min(6, daysPerWeek))) {
            case 1 -> List.of("FULL_BODY");
            case 2 -> List.of("FULL_BODY", "FULL_BODY_B");
            case 3 -> List.of("PUSH", "PULL", "LEGS");
            case 4 -> List.of("UPPER", "LOWER", "UPPER_B", "LOWER_B");
            case 5 -> List.of("PUSH", "PULL", "LEGS", "UPPER", "LOWER");
            default -> List.of("PUSH", "PULL", "LEGS", "PUSH_B", "PULL_B", "LEGS_B");
        };
    }

    private static List<MuscleGroup> groupsFor(String focus) {
        return switch (focus) {
            case "FULL_BODY", "FULL_BODY_B" -> List.of(MuscleGroup.LEGS, MuscleGroup.CHEST,
                    MuscleGroup.BACK, MuscleGroup.SHOULDERS, MuscleGroup.CORE);
            case "PUSH", "PUSH_B" -> List.of(MuscleGroup.CHEST, MuscleGroup.SHOULDERS, MuscleGroup.ARMS);
            case "PULL", "PULL_B" -> List.of(MuscleGroup.BACK, MuscleGroup.ARMS);
            case "LEGS", "LEGS_B" -> List.of(MuscleGroup.LEGS, MuscleGroup.CORE);
            case "UPPER", "UPPER_B" -> List.of(MuscleGroup.CHEST, MuscleGroup.BACK,
                    MuscleGroup.SHOULDERS, MuscleGroup.ARMS);
            default -> List.of(MuscleGroup.LEGS, MuscleGroup.CHEST, MuscleGroup.BACK);
        };
    }

    private static int setsFor(Goal goal, Experience experience) {
        int base = goal == Goal.STRENGTH ? 4 : 3;
        return experience == Experience.BEGINNER ? Math.max(2, base - 1) : base;
    }

    private static int repsFor(Goal goal) {
        return switch (goal) {
            case STRENGTH -> 5;
            case FAT_LOSS -> 15;
            default -> 10;
        };
    }

    private static double rpeFor(Goal goal) {
        return goal == Goal.STRENGTH ? 8.5 : 8.0;
    }

    /** 现有计划动作按肌群分组。 */
    private static Map<MuscleGroup, List<Exercise>> library(TrainingPlan plan) {
        Map<MuscleGroup, List<Exercise>> library = new LinkedHashMap<>();
        if (plan == null) {
            return library;
        }
        for (Exercise exercise : plan.getExercises()) {
            library.computeIfAbsent(exercise.getMuscleGroup(), key -> new ArrayList<>()).add(exercise);
        }
        return library;
    }

    /** 周计划涉及的全部动作（去重，按名称），用于应用到当前计划。 */
    public static List<Exercise> uniqueExercises(Week week) {
        Set<String> seen = new LinkedHashSet<>();
        List<Exercise> exercises = new ArrayList<>();
        for (Day day : week.days()) {
            for (PlanExercise planExercise : day.exercises()) {
                if (seen.add(planExercise.name())) {
                    exercises.add(new Exercise(planExercise.name(), planExercise.muscleGroup(),
                            planExercise.type()));
                }
            }
        }
        return exercises;
    }

    /** 生成用于预览 / 保存的 Markdown 文本。 */
    public static String toMarkdown(TrainingPlan plan, Week week) {
        LanguageManager lang = LanguageManager.getInstance();
        StringBuilder sb = new StringBuilder();
        sb.append("## ").append(lang.getString("plan.generator.preview.title")).append("\n");
        sb.append("- ").append(lang.getString("plan.generator.goal")).append(": ")
                .append(lang.getString("plan.generator.goal." + week.goal().name().toLowerCase())).append("\n");
        sb.append("- ").append(lang.getString("plan.generator.days")).append(": ")
                .append(week.daysPerWeek()).append("\n");
        sb.append("- ").append(lang.getString("plan.generator.experience")).append(": ")
                .append(lang.getString("plan.generator.experience." + week.experience().name().toLowerCase()))
                .append("\n\n");
        for (Day day : week.days()) {
            sb.append("### ").append(java.text.MessageFormat.format(
                    lang.getString("plan.generator.day"), day.index(), focusName(lang, day.focus())))
                    .append("\n");
            for (PlanExercise exercise : day.exercises()) {
                sb.append("- ").append(exercise.name()).append("  ")
                        .append(exercise.sets()).append("×").append(exercise.reps())
                        .append(" @ RPE ").append(String.format("%.1f", exercise.rpe())).append("\n");
            }
            sb.append("\n");
        }
        sb.append("**").append(lang.getString("plan.generator.deload.hint")).append("**\n");
        return sb.toString();
    }

    private static String focusName(LanguageManager lang, String focus) {
        String key = "plan.generator.focus." + focus.toLowerCase();
        String value = lang.getString(key);
        return value == null || value.equals(key) ? focus : value;
    }
}
