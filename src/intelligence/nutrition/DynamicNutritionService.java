package intelligence.nutrition;

import intelligence.DataCompleteness;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * ALG-04 动态营养模型（纯计算/决策，不写数据库、不做 UI、不调用 LLM）。
 *
 * <p>职责：</p>
 * <ol>
 *   <li>冷启动：信息足够时用 Mifflin-St Jeor + 活动系数；不足时用体重×30 粗略起点，
 *       明确标“初始估计”、可手改；缺体重不假设 70kg，禁止从照片/AI 臆测个人信息。</li>
 *   <li>TDEE 候选：委托 {@link TdeeEstimator}，低于门槛暂停更新并返回阻断原因。</li>
 *   <li>目标调整抑制：单周每日调整上限可配置；不为追求目标强行调整。</li>
 *   <li>安全闸门：未成年人/孕期/医疗/进食障碍情境不自动开减脂处方，必要时转介。</li>
 *   <li>数据不完整时保持当前目标，不强制更新。</li>
 * </ol>
 *
 * <p>本类无状态（策略在构造时固定），输出全部带算法版本、来源与数据充分度。</p>
 */
public final class DynamicNutritionService {

    private final NutritionPolicy defaultPolicy;

    /** 使用默认策略。 */
    public DynamicNutritionService() {
        this(NutritionPolicy.defaults());
    }

    /** 使用自定义策略（阈值仍受 {@link NutritionPolicy} 的合法范围约束）。 */
    public DynamicNutritionService(NutritionPolicy policy) {
        this.defaultPolicy = policy == null ? NutritionPolicy.defaults() : policy;
    }

    /** 当前默认策略。 */
    public NutritionPolicy policy() {
        return defaultPolicy;
    }

    /**
     * 计算一次营养评估：决定是否更新目标、保持当前目标、暂停或转介。
     */
    public NutritionAssessment assess(NutritionRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("营养评估请求不能为空");
        }
        NutritionPolicy policy = request.policy() == null ? defaultPolicy : request.policy();
        NutritionProfile profile = request.profile() == null ? NutritionProfile.empty() : request.profile();
        LocalDate asOf = request.asOfDate();
        LocalDateTime generatedAt = request.generatedAt() == null ? LocalDateTime.now() : request.generatedAt();
        LinkedHashSet<String> warnings = new LinkedHashSet<>();
        if (profile.goal() == null) {
            warnings.add(NutritionFlags.GOAL_DEFAULTED_MAINTENANCE);
        }
        NutritionGoal goal = profile.goal() == null ? NutritionGoal.MAINTENANCE : profile.goal();
        WeightTrend trend = WeightSmoother.analyze(request.weights(), asOf, WeightSmoothing.MEDIAN_7D);
        warnings.addAll(trend.qualityFlags());
        Double latestWeight = latestWeightKg(request.weights(), asOf);
        TdeeEstimate tdee = new TdeeEstimator(policy)
                .estimate(new TdeeEstimator.Input(asOf, request.weights(), request.dailyIntakes()));
        NutritionTargets current = request.currentTargets();
        List<String> evidenceRefs = evidenceRefs(trend, tdee, current);

        // 1) 完全不给新处方的情境：进食障碍风险 / 孕期哺乳期（仅保留当前目标并转介）。
        if (profile.blocksAnyPrescription()) {
            warnings.add(profile.eatingDisorderRisk()
                    ? NutritionFlags.EATING_DISORDER_REFERRAL : NutritionFlags.PREGNANCY_REFERRAL);
            return buildAssessment(NutritionDecision.REFERRAL_RECOMMENDED, current, tdee, trend,
                    warnings, evidenceRefs, generatedAt,
                    "安全敏感情境：不自动生成营养处方，保留当前目标并建议咨询专业人士");
        }

        // 2) 用户声明的特殊情境：暂停自动调整。
        if (request.contextFlags() != null && !request.contextFlags().isEmpty()) {
            warnings.add(NutritionFlags.PAUSED_BY_CONTEXT);
            for (NutritionContextFlag flag : request.contextFlags()) {
                if (flag != null) {
                    warnings.add(flag.warningCode());
                }
            }
            return buildAssessment(NutritionDecision.PAUSED, current, tdee, trend, warnings, evidenceRefs,
                    generatedAt, "存在训练阶段/旅行/疾病/快速波动等情境，暂停自动调整，保持当前目标");
        }

        boolean deficitBlocked = goal.requiresDeficit() && profile.blocksDeficit();
        if (deficitBlocked) {
            warnings.add(profile.isMinor()
                    ? NutritionFlags.MINOR_FAT_LOSS_BLOCKED : NutritionFlags.MEDICAL_FAT_LOSS_BLOCKED);
            warnings.add(profile.medicalCondition()
                    ? NutritionFlags.MEDICAL_REFERRAL : NutritionFlags.MINOR_SUPERVISION_RECOMMENDED);
            warnings.add(NutritionFlags.SAFETY_MAINTENANCE_ONLY);
            if (current != null) {
                return buildAssessment(NutritionDecision.REFERRAL_RECOMMENDED, current, tdee, trend,
                        warnings, evidenceRefs, generatedAt,
                        "安全限制：不采用新的减脂处方，保留当前目标并建议咨询专业人士");
            }
            NutritionTargets maintenance = latestWeight == null ? null
                    : maintenanceOnly(tdee, latestWeight, profile, warnings);
            NutritionAssessment assessment = buildAssessment(maintenance == null
                            ? NutritionDecision.INSUFFICIENT : NutritionDecision.REFERRAL_RECOMMENDED,
                    maintenance, tdee, trend, warnings, evidenceRefs, generatedAt,
                    "安全限制：只给出维持水平估计（非减脂处方），建议咨询专业人士");
            return applyRequestOverrides(assessment, request.overrides(), profile);
        }

        if (tdee.isAvailable()) {
            if (profile.isMinor()) {
                warnings.add(NutritionFlags.MINOR_SUPERVISION_RECOMMENDED);
            }
            if (profile.medicalCondition()) {
                warnings.add(NutritionFlags.MEDICAL_REFERRAL);
            }
            NutritionTargets targets = goalTargets(tdee, latestWeight, goal, profile, policy, current, warnings);
            NutritionAssessment assessment = buildAssessment(NutritionDecision.UPDATED, targets, tdee, trend,
                    warnings, evidenceRefs, generatedAt, updateSummary(goal, current, targets, policy));
            return applyRequestOverrides(assessment, request.overrides(), profile);
        }

        // 3) TDEE 不可用：有当前目标就保持，不硬算。
        warnings.addAll(tdee.blockers());
        if (current != null) {
            warnings.add(NutritionFlags.KEPT_CURRENT_INSUFFICIENT_DATA);
            return buildAssessment(NutritionDecision.KEPT_CURRENT, current, tdee, trend, warnings,
                    evidenceRefs, generatedAt, "数据未达门槛，保持当前目标，不强制更新");
        }

        // 4) 没有当前目标：缺体重则明确拒绝，绝不假设 70kg。
        if (latestWeight == null) {
            warnings.add(NutritionFlags.NO_WEIGHT_NO_ASSUMPTION);
            return buildAssessment(NutritionDecision.INSUFFICIENT, null, tdee, trend, warnings,
                    evidenceRefs, generatedAt, "缺少体重记录：不假设默认体重，不生成初始目标");
        }
        if (profile.isMinor()) {
            warnings.add(NutritionFlags.MINOR_SUPERVISION_RECOMMENDED);
        }
        if (profile.medicalCondition()) {
            warnings.add(NutritionFlags.MEDICAL_REFERRAL);
        }
        NutritionTargets coldStart = coldStartTargets(profile, latestWeight, warnings, evidenceRefs);
        NutritionAssessment assessment = buildAssessment(NutritionDecision.INITIAL_ESTIMATE, coldStart,
                tdee, trend, warnings, evidenceRefs, generatedAt,
                "数据不足，给出初始估计（可手动修改；减脂/增肌待趋势数据充分后评估）");
        return applyRequestOverrides(assessment, request.overrides(), profile);
    }

    /**
     * 仅冷启动（不读取趋势/饮食），供首次设置向导或设置页使用。
     *
     * @param profile         用户档案（null 视为空档案）
     * @param latestWeightKg  最近一次有效体重（null 表示未知）
     */
    public NutritionAssessment initialEstimate(NutritionProfile profile, Double latestWeightKg) {
        NutritionProfile effectiveProfile = profile == null ? NutritionProfile.empty() : profile;
        LinkedHashSet<String> warnings = new LinkedHashSet<>();
        if (effectiveProfile.goal() == null) {
            warnings.add(NutritionFlags.GOAL_DEFAULTED_MAINTENANCE);
        }
        if (latestWeightKg == null || !isValidWeight(latestWeightKg)) {
            warnings.add(NutritionFlags.NO_WEIGHT_NO_ASSUMPTION);
            return buildAssessment(NutritionDecision.INSUFFICIENT, null, null, null, warnings, List.of(),
                    LocalDateTime.now(), "缺少体重记录：不假设默认体重，不生成初始目标");
        }
        if (effectiveProfile.blocksAnyPrescription()) {
            warnings.add(effectiveProfile.eatingDisorderRisk()
                    ? NutritionFlags.EATING_DISORDER_REFERRAL : NutritionFlags.PREGNANCY_REFERRAL);
            return buildAssessment(NutritionDecision.REFERRAL_RECOMMENDED, null, null, null, warnings,
                    List.of("weight:latest"), LocalDateTime.now(),
                    "安全敏感情境：不自动生成营养处方，建议咨询专业人士");
        }
        boolean deficitBlocked = (effectiveProfile.goal() == NutritionGoal.FAT_LOSS
                || effectiveProfile.goal() == NutritionGoal.RECOMPOSITION) && effectiveProfile.blocksDeficit();
        List<String> evidenceRefs = List.of("weight:latest");
        NutritionTargets targets = coldStartTargets(effectiveProfile, latestWeightKg, warnings, evidenceRefs);
        if (deficitBlocked) {
            warnings.add(effectiveProfile.isMinor()
                    ? NutritionFlags.MINOR_FAT_LOSS_BLOCKED : NutritionFlags.MEDICAL_FAT_LOSS_BLOCKED);
            warnings.add(effectiveProfile.medicalCondition()
                    ? NutritionFlags.MEDICAL_REFERRAL : NutritionFlags.MINOR_SUPERVISION_RECOMMENDED);
            warnings.add(NutritionFlags.SAFETY_MAINTENANCE_ONLY);
            targets = targets.withWarnings(List.copyOf(warnings));
            return buildAssessment(NutritionDecision.REFERRAL_RECOMMENDED, targets, null, null, warnings,
                    evidenceRefs, LocalDateTime.now(),
                    "安全限制：只给出维持水平估计（非减脂处方），建议咨询专业人士");
        }
        if (effectiveProfile.isMinor()) {
            warnings.add(NutritionFlags.MINOR_SUPERVISION_RECOMMENDED);
        }
        if (effectiveProfile.medicalCondition()) {
            warnings.add(NutritionFlags.MEDICAL_REFERRAL);
        }
        targets = targets.withWarnings(List.copyOf(warnings));
        return buildAssessment(NutritionDecision.INITIAL_ESTIMATE, targets, null, null, warnings,
                evidenceRefs, LocalDateTime.now(),
                "按用户提供信息给出初始估计（可手动修改）");
    }

    /**
     * 应用/清理手动覆盖：用户显式输入不被静默改写；不一致只标记标签容差差异。
     */
    public NutritionTargets applyManualOverrides(NutritionTargets base, MacroOverrides overrides) {
        if (base == null) {
            throw new IllegalArgumentException("基础目标不能为空");
        }
        if (overrides == null || overrides.isEmpty()) {
            return base;
        }
        LinkedHashSet<String> warnings = new LinkedHashSet<>(base.warnings());
        warnings.add(NutritionFlags.MANUAL_OVERRIDES_APPLIED);
        double calories = overrides.caloriesKcal() != null ? overrides.caloriesKcal() : base.caloriesKcal();
        double protein = overrides.proteinG() != null ? overrides.proteinG() : base.proteinG();
        double fat = overrides.fatG() != null ? overrides.fatG() : base.fatG();
        double carbs;
        boolean carbsClamped = false;
        if (overrides.carbsG() != null) {
            carbs = overrides.carbsG();
        } else {
            double remaining = calories - protein * NutritionAlgorithmVersion.KCAL_PER_G_PROTEIN
                    - fat * NutritionAlgorithmVersion.KCAL_PER_G_FAT;
            if (remaining < 0) {
                carbsClamped = true;
                remaining = 0;
            }
            carbs = remaining / NutritionAlgorithmVersion.KCAL_PER_G_CARB;
        }
        if (carbsClamped) {
            warnings.add(NutritionFlags.MACRO_CARBS_CLAMPED_TO_ZERO);
        }
        double safetyFloor = NutritionAlgorithmVersion.CALORIE_FLOOR_FEMALE_KCAL;
        if (overrides.caloriesKcal() != null && calories < safetyFloor) {
            warnings.add(NutritionFlags.MANUAL_CALORIES_BELOW_SAFETY_FLOOR);
        }
        MacroTargetCalculator.MacroSplit split = new MacroTargetCalculator.MacroSplit(protein, fat, carbs);
        MacroEnergyCheck check = MacroTargetCalculator.check(calories, split);
        if (!check.consistent()) {
            warnings.add(NutritionFlags.MACRO_CALORIE_MISMATCH_LABEL_TOLERANCE);
        }
        return new NutritionTargets(calories, protein, fat, carbs, base.initialEstimate(),
                base.uncertaintyLowKcal(), base.uncertaintyHighKcal(), base.uncertaintyNote(), check,
                base.dataCompleteness(), NutritionAlgorithmVersion.ALG_04, base.sourceIds(),
                List.copyOf(warnings), base.basedOn() + " + MANUAL_OVERRIDES");
    }

    // ------------------------------------------------------------------
    // 私有实现
    // ------------------------------------------------------------------

    /** 最终目标：维持热量 × (1+目标比例)，再受单周调整上限与安全线约束。 */
    private NutritionTargets goalTargets(TdeeEstimate tdee, Double latestWeight, NutritionGoal goal,
                                         NutritionProfile profile, NutritionPolicy policy,
                                         NutritionTargets current, Set<String> warnings) {
        double maintenance = tdee.candidateKcalPerDay();
        double ratio = goal.defaultEnergyRatio();
        double raw = maintenance * (1.0 + ratio);
        double safetyFloor = calorieFloor(profile.sex());
        double calories;
        boolean capped = false;
        if (current != null) {
            double delta = raw - current.caloriesKcal();
            double cap = policy.weeklyAdjustmentCapKcal();
            double applied = Math.max(-cap, Math.min(cap, delta));
            if (Math.abs(delta) > cap + 1e-9) {
                capped = true;
                warnings.add(NutritionFlags.WEEKLY_ADJUSTMENT_CAPPED);
            }
            calories = current.caloriesKcal() + applied;
        } else {
            calories = raw;
        }
        if (calories < safetyFloor) {
            calories = safetyFloor;
            warnings.add(NutritionFlags.CALORIE_FLOOR_APPLIED);
        }
        calories = roundToStep(calories);
        MacroTargetCalculator.MacroSplit split = MacroTargetCalculator.derive(calories, latestWeight, goal,
                profile.macroPreference());
        MacroEnergyCheck check = MacroTargetCalculator.check(calories, split);
        Double low = tdee.uncertaintyLowKcalPerDay() == null ? null
                : Math.max(safetyFloor, tdee.uncertaintyLowKcalPerDay() * (1.0 + ratio));
        Double high = tdee.uncertaintyHighKcalPerDay() == null ? null
                : tdee.uncertaintyHighKcalPerDay() * (1.0 + ratio);
        String uncertaintyNote = tdee.uncertaintyNote();
        if (capped) {
            uncertaintyNote = (uncertaintyNote == null ? "" : uncertaintyNote + "；")
                    + "已应用单周调整上限，实际目标与区间端点可能不同。";
        }
        NutritionTargets targets = new NutritionTargets(calories, split.proteinG(), split.fatG(),
                split.carbsG(), false, low, high, uncertaintyNote, check,
                tdee.dataCompleteness(), NutritionAlgorithmVersion.ALG_04, tdee.sourceIds(),
                List.of(), "TDEE_CANDIDATE_WINDOW_" + tdee.windowDays() + "D_GOAL_" + goal.name()
                        + (capped ? "_WEEKLY_ADJUSTMENT_CAPPED" : ""));
        return targets.withWarnings(List.copyOf(warnings));
    }

    /** 只给维持水平（安全限制/减脂被阻止时的替代），不是减脂处方。 */
    private NutritionTargets maintenanceOnly(TdeeEstimate tdee, double latestWeight, NutritionProfile profile,
                                             Set<String> warnings) {
        return maintenanceTargets(tdee, latestWeight, profile, warnings, "SAFETY_RESTRICTED_MAINTENANCE");
    }

    private NutritionTargets maintenanceTargets(TdeeEstimate tdee, double latestWeight,
                                                NutritionProfile profile, Set<String> warnings,
                                                String basedOn) {
        double calories = tdee == null || tdee.candidateKcalPerDay() == null
                ? latestWeight * NutritionAlgorithmVersion.COLD_START_WEIGHT_FACTOR_KCAL_PER_KG
                : tdee.candidateKcalPerDay();
        double safetyFloor = calorieFloor(profile.sex());
        if (calories < safetyFloor) {
            calories = safetyFloor;
            warnings.add(NutritionFlags.CALORIE_FLOOR_APPLIED);
        }
        calories = roundToStep(calories);
        MacroTargetCalculator.MacroSplit split = MacroTargetCalculator.derive(calories, latestWeight,
                NutritionGoal.MAINTENANCE, profile.macroPreference());
        MacroEnergyCheck check = MacroTargetCalculator.check(calories, split);
        Double low = tdee == null || tdee.uncertaintyLowKcalPerDay() == null ? null
                : Math.max(safetyFloor, tdee.uncertaintyLowKcalPerDay());
        Double high = tdee == null ? null : tdee.uncertaintyHighKcalPerDay();
        String note = tdee == null ? null : tdee.uncertaintyNote();
        return new NutritionTargets(calories, split.proteinG(), split.fatG(), split.carbsG(), false,
                low, high, note, check, tdee == null ? DataCompleteness.PARTIAL : tdee.dataCompleteness(),
                NutritionAlgorithmVersion.ALG_04, tdee == null ? List.of() : tdee.sourceIds(),
                List.of(), basedOn).withWarnings(List.copyOf(warnings));
    }

    /** 冷启动：有足够成年信息用 Mifflin-St Jeor + 活动系数，否则体重×30 粗略起点。 */
    private NutritionTargets coldStartTargets(NutritionProfile profile, double latestWeight,
                                              Set<String> warnings, List<String> evidenceRefs) {
        double maintenance;
        String basedOn;
        if (profile.completeForMifflin()) {
            double bmr = 10.0 * latestWeight
                    + 6.25 * profile.heightCm()
                    - 5.0 * profile.ageYears()
                    + (profile.sex() == Sex.MALE
                    ? NutritionAlgorithmVersion.MIFFLIN_MALE_CONSTANT
                    : NutritionAlgorithmVersion.MIFFLIN_FEMALE_CONSTANT);
            maintenance = bmr * profile.activityLevel().factor();
            basedOn = "COLD_START_" + NutritionAlgorithmVersion.BMR_FORMULA_MIFFLIN_ST_JEOR
                    + "_ACTIVITY_" + profile.activityLevel().name();
        } else {
            maintenance = latestWeight * NutritionAlgorithmVersion.COLD_START_WEIGHT_FACTOR_KCAL_PER_KG;
            basedOn = "COLD_START_WEIGHT_X30";
            warnings.add(NutritionFlags.ROUGH_START_WEIGHT_X30);
            if (profile.sex() == Sex.UNSPECIFIED) {
                warnings.add(NutritionFlags.SEX_UNSPECIFIED_FALLBACK);
            }
            if (profile.activityLevel() == null) {
                warnings.add(NutritionFlags.ACTIVITY_UNSPECIFIED_FALLBACK);
            }
        }
        warnings.add(NutritionFlags.INITIAL_ESTIMATE);
        warnings.add(NutritionFlags.COLD_START_MAINTENANCE_ONLY);
        double safetyFloor = calorieFloor(profile.sex());
        double calories = Math.max(safetyFloor, roundToStep(maintenance));
        if (roundToStep(maintenance) < safetyFloor) {
            warnings.add(NutritionFlags.CALORIE_FLOOR_APPLIED);
        }
        MacroTargetCalculator.MacroSplit split = MacroTargetCalculator.derive(calories, latestWeight,
                NutritionGoal.MAINTENANCE, profile.macroPreference());
        MacroEnergyCheck check = MacroTargetCalculator.check(calories, split);
        double band = Math.max(NutritionAlgorithmVersion.TDEE_UNCERTAINTY_BASE_KCAL,
                calories * NutritionAlgorithmVersion.COLD_START_UNCERTAINTY_RATIO);
        String note = "冷启动公式/活动系数误差较大，且未结合体重趋势；区间为启发式，不是概率置信区间。";
        return new NutritionTargets(calories, split.proteinG(), split.fatG(), split.carbsG(), true,
                Math.max(0.0, calories - band), calories + band, note, check,
                DataCompleteness.PARTIAL, NutritionAlgorithmVersion.ALG_04,
                capEvidence(evidenceRefs), List.copyOf(warnings), basedOn);
    }

    /** 应用请求中的手动覆盖（在决策后统一处理，保证手动值优先且不被静默改写）。 */
    private NutritionAssessment applyRequestOverrides(NutritionAssessment assessment, MacroOverrides overrides,
                                                      NutritionProfile profile) {
        if (overrides == null || overrides.isEmpty() || assessment.targets() == null) {
            return assessment;
        }
        NutritionTargets adjusted = applyManualOverrides(assessment.targets(), overrides);
        LinkedHashSet<String> warnings = new LinkedHashSet<>(assessment.warnings());
        warnings.addAll(adjusted.warnings());
        return new NutritionAssessment(assessment.decision(), adjusted, assessment.tdeeEstimate(),
                assessment.weightTrend(), List.copyOf(warnings), assessment.evidenceRefs(),
                assessment.algorithmVersion(), assessment.dataCompleteness(), assessment.summary(),
                assessment.generatedAt());
    }

    private NutritionAssessment buildAssessment(NutritionDecision decision, NutritionTargets targets,
                                                TdeeEstimate tdee, WeightTrend trend,
                                                Set<String> warnings, List<String> evidenceRefs,
                                                LocalDateTime generatedAt, String summary) {
        DataCompleteness completeness;
        if (targets != null) {
            completeness = tdee == null ? targets.dataCompleteness()
                    : DataCompleteness.worst(targets.dataCompleteness(), tdee.dataCompleteness());
        } else {
            completeness = tdee == null ? DataCompleteness.INSUFFICIENT : tdee.dataCompleteness();
        }
        if (decision == NutritionDecision.INSUFFICIENT) {
            completeness = DataCompleteness.INSUFFICIENT;
        }
        LinkedHashSet<String> merged = new LinkedHashSet<>(warnings);
        if (targets != null) {
            merged.addAll(targets.warnings());
        }
        return new NutritionAssessment(decision, targets, tdee, trend, List.copyOf(merged),
                capEvidence(evidenceRefs), NutritionAlgorithmVersion.ALG_04, completeness, summary,
                generatedAt);
    }

    private String updateSummary(NutritionGoal goal, NutritionTargets current, NutritionTargets targets,
                                 NutritionPolicy policy) {
        if (targets == null) {
            return "未生成目标";
        }
        String direction = current == null ? "首次设定"
                : targets.caloriesKcal() > current.caloriesKcal() ? "上调"
                : targets.caloriesKcal() < current.caloriesKcal() ? "下调" : "维持不变";
        return String.format(Locale.ROOT,
                "按 TDEE 候选与目标 %s 更新：%s %.0f kcal/天（单周调整上限 %d kcal/天）",
                goal.name(), direction, targets.caloriesKcal(), policy.weeklyAdjustmentCapKcal());
    }

    private static double roundToStep(double value) {
        int step = NutritionAlgorithmVersion.CALORIE_ROUNDING_STEP_KCAL;
        return Math.round(value / step) * (double) step;
    }

    private static double calorieFloor(Sex sex) {
        return sex == Sex.MALE ? NutritionAlgorithmVersion.CALORIE_FLOOR_MALE_KCAL
                : NutritionAlgorithmVersion.CALORIE_FLOOR_FEMALE_KCAL;
    }

    private static boolean isValidWeight(double weightKg) {
        return Double.isFinite(weightKg)
                && weightKg >= NutritionAlgorithmVersion.MIN_WEIGHT_KG
                && weightKg <= NutritionAlgorithmVersion.MAX_WEIGHT_KG;
    }

    private static Double latestWeightKg(List<WeightSample> weights, LocalDate asOf) {
        List<WeightSample> valid = WeightSmoother.validSamples(weights, asOf);
        if (valid.isEmpty()) {
            return null;
        }
        return valid.get(valid.size() - 1).weightKg();
    }

    private static List<String> evidenceRefs(WeightTrend trend, TdeeEstimate tdee, NutritionTargets current) {
        List<String> refs = new ArrayList<>();
        if (current != null) {
            refs.add("current-target:calories=" + current.caloriesKcal());
        }
        if (trend != null) {
            refs.addAll(trend.sourceIds());
        }
        if (tdee != null) {
            refs.addAll(tdee.sourceIds());
        }
        return capEvidence(refs);
    }

    private static List<String> capEvidence(List<String> refs) {
        if (refs == null) {
            return List.of();
        }
        LinkedHashSet<String> distinct = new LinkedHashSet<>(refs);
        if (distinct.size() <= NutritionAlgorithmVersion.MAX_EVIDENCE_REFS) {
            return List.copyOf(distinct);
        }
        List<String> limited = new ArrayList<>(distinct);
        return List.copyOf(limited.subList(0, NutritionAlgorithmVersion.MAX_EVIDENCE_REFS));
    }
}
