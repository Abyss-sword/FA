package intelligence.nutrition;

/**
 * 用户自愿提供的营养档案（可选信息）。
 *
 * <p>所有字段都可空：算法不得从姓名/照片/AI 推断年龄、性别、身高或健康状况；
 * 信息不足时退回明确的粗略起点并在输出中标注，而不是填充默认人设。</p>
 *
 * @param ageYears              年龄（岁），可空
 * @param sex                   自报性别，可空（按 UNSPECIFIED 处理）
 * @param heightCm              身高（cm），可空
 * @param goal                  当前目标，可空（服务按维持处理并提示）
 * @param activityLevel         自报活动水平，可空
 * @param macroPreference       宏量偏好，可空（按均衡处理）
 * @param pregnantOrBreastfeeding 孕期/哺乳期，默认 false
 * @param medicalCondition      需要医疗饮食指导的疾病，默认 false
 * @param eatingDisorderRisk    进食障碍风险标记，默认 false
 */
public record NutritionProfile(Integer ageYears, Sex sex, Double heightCm, NutritionGoal goal,
                               ActivityLevel activityLevel, MacroPreference macroPreference,
                               boolean pregnantOrBreastfeeding, boolean medicalCondition,
                               boolean eatingDisorderRisk) {

    public NutritionProfile {
        if (ageYears != null && (ageYears < 1 || ageYears > NutritionAlgorithmVersion.MAX_AGE_YEARS)) {
            throw new IllegalArgumentException("年龄必须在 1–" + NutritionAlgorithmVersion.MAX_AGE_YEARS + " 之间");
        }
        if (heightCm != null && (!Double.isFinite(heightCm)
                || heightCm < NutritionAlgorithmVersion.MIN_HEIGHT_CM
                || heightCm > NutritionAlgorithmVersion.MAX_HEIGHT_CM)) {
            throw new IllegalArgumentException("身高必须在 " + NutritionAlgorithmVersion.MIN_HEIGHT_CM
                    + "–" + NutritionAlgorithmVersion.MAX_HEIGHT_CM + " cm 之间");
        }
        sex = sex == null ? Sex.UNSPECIFIED : sex;
        macroPreference = macroPreference == null ? MacroPreference.BALANCED : macroPreference;
    }

    /** 空档案：没有任何用户信息。 */
    public static NutritionProfile empty() {
        return new NutritionProfile(null, Sex.UNSPECIFIED, null, null, null, MacroPreference.BALANCED,
                false, false, false);
    }

    /** 是否未成年人（年龄未知时不视为未成年人，但也不得推断为成年人）。 */
    public boolean isMinor() {
        return ageYears != null && ageYears < NutritionAlgorithmVersion.ADULT_AGE_YEARS;
    }

    /** 是否为明确成年人。 */
    public boolean isKnownAdult() {
        return ageYears != null && ageYears >= NutritionAlgorithmVersion.ADULT_AGE_YEARS;
    }

    /** 是否具备用 Mifflin-St Jeor + 活动系数做冷启动的全部成年信息。 */
    public boolean completeForMifflin() {
        return isKnownAdult()
                && sex != Sex.UNSPECIFIED
                && heightCm != null
                && activityLevel != null;
    }

    /** 是否有任何安全敏感标记。 */
    public boolean safetySensitive() {
        return isMinor() || pregnantOrBreastfeeding || medicalCondition || eatingDisorderRisk;
    }

    /** 当前情境是否禁止自动开能量缺口（减脂/重组）。 */
    public boolean blocksDeficit() {
        return isMinor() || pregnantOrBreastfeeding || medicalCondition || eatingDisorderRisk;
    }

    /** 当前情境是否完全不给新营养处方（只保留当前目标并转介）。 */
    public boolean blocksAnyPrescription() {
        return pregnantOrBreastfeeding || eatingDisorderRisk;
    }
}
