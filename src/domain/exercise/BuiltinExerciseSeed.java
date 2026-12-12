package domain.exercise;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import service.ExerciseCatalog;
import service.ExerciseGuideLibrary;

/**
 * 内置动作种子数据生成器（EX-01）：从现有 {@link ExerciseCatalog}（1154 条）与
 * {@link ExerciseGuideLibrary}（36 个要领）派生 v9 迁移要写入的领域记录。
 *
 * <p>说明：历史目录只有 name/muscleGroup/type/equipment，本类只做</p>
 * <ul>
 *   <li>确定性稳定 ID（{@link ExerciseIds#builtinId(String)}）；</li>
 *   <li>追踪类型/动作模式启发式推断（保留依据，未知为 CUSTOM/null）；</li>
 *   <li>多对多肌群：PRIMARY 来自目录 + 目录区域细分归因；SECONDARY 为动作模式启发式，
 *       并在 attribution 中标记，不冒充生理测量；</li>
 *   <li>常用 100 的英文名、别名、教学映射（{@link CommonExercises}）；其余动作英文名保持 NULL；</li>
 *   <li>变式父级：仅当名称带“版本 N/变式”且去掉后缀后能在目录中找到同源动作。</li>
 * </ul>
 *
 * <p>本类是“服务目录 → 领域种子”的只读适配器；迁移在事务中调用一次，结果由
 * {@code storage.migration.V9ExerciseMigration} 落库。数据自检失败时抛异常，让迁移回滚，
 * 而不是静默写入半套数据。</p>
 */
public final class BuiltinExerciseSeed {

    /** 现有内置目录条目数（EX-01 基线；目录变更时迁移测试应同步更新）。 */
    public static final int EXPECTED_CATALOG_SIZE = 1154;

    /** 单条内置动作的完整种子（记录 + 别名 + 肌群 + 教学映射）。 */
    public record SeedExercise(ExerciseRecord record, List<ExerciseAlias> aliases,
                               List<MuscleAttribution> muscles, ExerciseTeaching teaching) {

        public SeedExercise {
            aliases = aliases == null ? List.of() : List.copyOf(aliases);
            muscles = muscles == null ? List.of() : List.copyOf(muscles);
        }
    }

    private BuiltinExerciseSeed() {
    }

    /** 生成全部内置动作种子；失败抛 {@link IllegalStateException}（迁移据此回滚）。 */
    public static List<SeedExercise> load() {
        List<Exercise> catalog = ExerciseCatalog.displayList(new TrainingPlan("内置动作库"));
        if (catalog.size() != EXPECTED_CATALOG_SIZE) {
            throw new IllegalStateException("内置动作目录条目应为 " + EXPECTED_CATALOG_SIZE
                    + "，实际 " + catalog.size() + "；请同步更新 EX-01 基线");
        }
        Map<String, Exercise> byName = new LinkedHashMap<>();
        Map<String, Exercise> byNormalizedName = new LinkedHashMap<>();
        List<String> names = new ArrayList<>();
        for (Exercise exercise : catalog) {
            names.add(exercise.getName());
            byName.put(exercise.getName(), exercise);
            String normalized = ExerciseIds.normalizeName(exercise.getName());
            Exercise previous = byNormalizedName.put(normalized, exercise);
            if (previous != null) {
                throw new IllegalStateException("内置动作归一化重名：" + previous.getName()
                        + " / " + exercise.getName());
            }
        }
        List<String> problems = CommonExercises.validate(names,
                guideKey -> guideExists(guideKey, MuscleGroup.OTHERS, ExerciseType.BODYWEIGHT));
        if (!problems.isEmpty()) {
            throw new IllegalStateException("常用 100 动作数据自检失败："
                    + String.join("；", problems));
        }
        List<SeedExercise> seeds = new ArrayList<>(catalog.size());
        for (Exercise exercise : catalog) {
            seeds.add(seed(exercise, byNormalizedName));
        }
        return List.copyOf(seeds);
    }

    private static SeedExercise seed(Exercise exercise, Map<String, Exercise> byNormalizedName) {
        String exerciseId = ExerciseIds.builtinId(exercise.getName());
        String equipment = ExerciseCatalog.equipmentOf(exercise);
        TrackingInference tracking = ExerciseIds.inferTracking(exercise.getExerciseType(),
                exercise.getMuscleGroup(), equipment, exercise.getName());
        MovementPattern pattern = ExerciseIds.inferMovementPattern(exercise.getMuscleGroup(),
                exercise.getName());
        CommonExercises.CommonExercise common = CommonExercises.byNameZh(exercise.getName());
        String nameEn = common == null ? null : common.nameEn();
        String parentId = parentId(exercise, byNormalizedName);

        List<ExerciseAlias> aliases = new ArrayList<>();
        Set<String> normalizedAliases = new LinkedHashSet<>();
        addAlias(aliases, normalizedAliases, exerciseId, exercise.getName(), AliasSource.CATALOG, 1.0);
        if (nameEn != null) {
            addAlias(aliases, normalizedAliases, exerciseId, nameEn, AliasSource.CATALOG, 1.0);
        }
        if (common != null) {
            for (String alias : common.aliases()) {
                addAlias(aliases, normalizedAliases, exerciseId, alias, AliasSource.CATALOG, 0.9);
            }
        }

        List<MuscleAttribution> muscles = new ArrayList<>();
        muscles.add(new MuscleAttribution(exerciseId, exercise.getMuscleGroup(), MuscleRole.PRIMARY,
                primaryAttribution(exercise), 1));
        for (MuscleGroup secondary : secondaryMuscles(pattern, exercise.getMuscleGroup())) {
            muscles.add(new MuscleAttribution(exerciseId, secondary, MuscleRole.SECONDARY,
                    "heuristic:movementPattern=" + pattern.name() + ";version=1", 1));
        }

        ExerciseTeaching teaching = teaching(exerciseId, exercise, common);
        ExerciseRecord record = new ExerciseRecord(exerciseId, exercise.getName(), nameEn,
                aliases.stream().map(ExerciseAlias::alias).toList(), tracking.trackingType(),
                equipment, pattern, List.of(exercise.getMuscleGroup()),
                muscles.stream().filter(muscle -> muscle.role() == MuscleRole.SECONDARY)
                        .map(MuscleAttribution::muscleGroup).toList(),
                parentId, ExerciseSource.BUILTIN, null, false, true);
        return new SeedExercise(record, aliases, muscles, teaching);
    }

    /** 记录主肌群归因：目录肌群 + 可用的目录区域细分（如 back.lats），不推断其它肌群。 */
    private static String primaryAttribution(Exercise exercise) {
        StringBuilder attribution = new StringBuilder("catalog:muscleGroup=")
                .append(exercise.getMuscleGroup().name());
        for (String regionKey : ExerciseCatalog.regionKeys(exercise.getMuscleGroup())) {
            if (ExerciseCatalog.matchesRegion(exercise, exercise.getMuscleGroup(), regionKey)) {
                attribution.append(";catalog:region=").append(regionKey);
                break;
            }
        }
        return attribution.toString();
    }

    /**
     * 协同肌群启发式：只按动作模式给出相近发力链，并在 attribution 标 heuristic；
     * 无法判断动作模式时返回空（未知不伪造）。
     */
    private static List<MuscleGroup> secondaryMuscles(MovementPattern pattern, MuscleGroup primary) {
        if (pattern == null) {
            return List.of();
        }
        List<MuscleGroup> candidates = switch (pattern) {
            case SQUAT -> primary == MuscleGroup.LEGS
                    ? List.of(MuscleGroup.GLUTES, MuscleGroup.CORE)
                    : primary == MuscleGroup.GLUTES
                    ? List.of(MuscleGroup.LEGS, MuscleGroup.CORE) : List.of();
            case HINGE -> primary == MuscleGroup.LEGS || primary == MuscleGroup.GLUTES
                    ? List.of(MuscleGroup.GLUTES, MuscleGroup.BACK, MuscleGroup.CORE)
                    : primary == MuscleGroup.BACK
                    ? List.of(MuscleGroup.GLUTES, MuscleGroup.LEGS) : List.of();
            case LUNGE -> List.of(MuscleGroup.GLUTES, MuscleGroup.CORE);
            case HORIZONTAL_PUSH -> primary == MuscleGroup.CHEST
                    ? List.of(MuscleGroup.SHOULDERS, MuscleGroup.ARMS) : List.of();
            case VERTICAL_PUSH -> primary == MuscleGroup.SHOULDERS
                    ? List.of(MuscleGroup.ARMS, MuscleGroup.CHEST) : List.of();
            case HORIZONTAL_PULL -> primary == MuscleGroup.BACK
                    ? List.of(MuscleGroup.ARMS, MuscleGroup.SHOULDERS) : List.of();
            case VERTICAL_PULL -> primary == MuscleGroup.BACK
                    ? List.of(MuscleGroup.ARMS) : List.of();
            case CARRY -> List.of(MuscleGroup.CORE, MuscleGroup.TRAPS);
            default -> List.of();
        };
        return candidates.stream().filter(muscle -> muscle != primary)
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
    }

    private static ExerciseTeaching teaching(String exerciseId, Exercise exercise,
                                             CommonExercises.CommonExercise common) {
        if (common != null) {
            return switch (common.guideMatchType()) {
                case EXACT -> {
                    requireGuide(exercise.getName(), exercise);
                    yield new ExerciseTeaching(exerciseId, exercise.getName(),
                            GuideMatchType.EXACT, "ExerciseGuideLibrary", null);
                }
                case REUSED -> {
                    requireGuide(common.guideKey(), exercise);
                    yield new ExerciseTeaching(exerciseId, common.guideKey(),
                            GuideMatchType.REUSED, "ExerciseGuideLibrary",
                            "复用「" + common.guideKey()
                                    + "」要领；动作模式相近，器械/角度差异需自行调整");
                }
                case TODO -> new ExerciseTeaching(exerciseId, null, GuideMatchType.TODO,
                        "PENDING_GUIDE",
                        "待补教学：ExerciseGuideLibrary 未收录且无可复用模式（M3 教学完善项）");
            };
        }
        if (guideExists(exercise.getName(), exercise.getMuscleGroup(),
                exercise.getExerciseType())) {
            return new ExerciseTeaching(exerciseId, exercise.getName(), GuideMatchType.EXACT,
                    "ExerciseGuideLibrary", null);
        }
        return null;
    }

    private static void requireGuide(String guideKey, Exercise exercise) {
        if (!guideExists(guideKey, exercise.getMuscleGroup(), exercise.getExerciseType())) {
            throw new IllegalStateException("教学映射键不存在于 ExerciseGuideLibrary："
                    + exercise.getName() + " -> " + guideKey);
        }
    }

    private static boolean guideExists(String guideKey, MuscleGroup group, ExerciseType type) {
        if (guideKey == null || guideKey.isBlank()) {
            return false;
        }
        return ExerciseGuideLibrary.hasGuide(new Exercise(guideKey, group, type));
    }

    private static void addAlias(List<ExerciseAlias> aliases, Set<String> normalized,
                                 String exerciseId, String alias, AliasSource source,
                                 double confidence) {
        if (alias == null || alias.isBlank()) {
            return;
        }
        String trimmed = alias.trim();
        String key = ExerciseIds.matchKey(trimmed);
        if (key.isBlank() || !normalized.add(key)) {
            return;
        }
        aliases.add(new ExerciseAlias(exerciseId, trimmed, key, source, confidence));
    }

    /** 变式父级：仅“版本 N / vN / _变式 / 末尾序号”这类明确变式，且去掉后缀后确有同源动作。 */
    private static String parentId(Exercise exercise, Map<String, Exercise> byNormalizedName) {
        String base = ExerciseIds.variantBaseName(exercise.getName());
        String normalized = ExerciseIds.normalizeName(exercise.getName());
        if (base.isBlank() || base.equals(normalized)) {
            return null;
        }
        Exercise parent = byNormalizedName.get(base);
        if (parent == null || parent.getName().equals(exercise.getName())) {
            return null;
        }
        return ExerciseIds.builtinId(parent.getName());
    }

}
