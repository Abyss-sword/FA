package intelligence.nutrition;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * ALG-04 输入：用户档案 + 体重序列 + 每日摄入 + 当前目标 + 情境标记 + 策略/手动覆盖。
 *
 * <p>所有 list 都做防御性拷贝；currentTargets 为空表示用户还没有目标（可给冷启动初始估计）。
 * asOfDate 必填，保证同一输入可复现（不隐式使用系统日期）。</p>
 *
 * @param profile        用户档案（可为 null，视为空档案）
 * @param weights        体重序列
 * @param dailyIntakes   每日摄入
 * @param currentTargets 当前营养目标（可空）
 * @param contextFlags   用户声明的特殊情境（训练阶段/旅行/疾病/快速波动）
 * @param policy         策略（null 使用默认）
 * @param overrides      手动覆盖（null 视为无）
 * @param asOfDate       统计截止日（必填）
 * @param generatedAt    生成时间（null 用当前时间；测试可固定）
 */
public record NutritionRequest(NutritionProfile profile, List<WeightSample> weights,
                               List<DailyIntake> dailyIntakes, NutritionTargets currentTargets,
                               Set<NutritionContextFlag> contextFlags, NutritionPolicy policy,
                               MacroOverrides overrides, LocalDate asOfDate, LocalDateTime generatedAt) {

    public NutritionRequest {
        if (asOfDate == null) {
            throw new IllegalArgumentException("assess 截止日不能为空");
        }
        weights = weights == null ? List.of() : List.copyOf(weights);
        dailyIntakes = dailyIntakes == null ? List.of() : List.copyOf(dailyIntakes);
        contextFlags = contextFlags == null ? Set.of() : Set.copyOf(contextFlags);
        overrides = overrides == null ? MacroOverrides.empty() : overrides;
    }

    /** 便捷构造：最小输入（无当前目标、无情境、无手动覆盖）。 */
    public static NutritionRequest of(NutritionProfile profile, List<WeightSample> weights,
                                      List<DailyIntake> dailyIntakes, LocalDate asOfDate) {
        return new NutritionRequest(profile, weights, dailyIntakes, null, Set.of(), null,
                MacroOverrides.empty(), asOfDate, null);
    }

    /** 复制并替换当前目标（供周报/设置页联动）。 */
    public NutritionRequest withCurrentTargets(NutritionTargets newCurrentTargets) {
        return new NutritionRequest(profile, weights, dailyIntakes, newCurrentTargets, contextFlags,
                policy, overrides, asOfDate, generatedAt);
    }
}
