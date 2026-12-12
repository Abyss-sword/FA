package model;

import util.LanguageManager;

/**
 * 肌肉群枚举
 */
public enum MuscleGroup {
    LEGS("腿部"),
    CHEST("胸部"),
    BACK("背部"),
    SHOULDERS("肩部"),
    ARMS("手臂"),
    CORE("核心"),
    GLUTES("臀部"),
    CALVES("小腿"),
    NECK("颈部"),
    SERRATUS("前锯肌"),
    TRAPS("斜方肌"),
    FUNCTIONAL("功能性"),
    CARDIO("有氧"),
    FULL_BODY("全身"),
    TIMED("计时动作"),
    TABATA("Tabata"),
    STRETCH("拉伸"),
    WARMUP("热身"),
    OTHERS("其他");

    private final String description;

    MuscleGroup(String description) {
        this.description = description;
    }

    public String getDescription() {
        LanguageManager langManager = LanguageManager.getInstance();
        String key = "muscle.group." + this.name().toLowerCase();
        String localized = langManager.getString(key);
        // 如果找不到资源键，返回默认描述
        return localized != null && !localized.equals(key) ? localized : description;
    }
}