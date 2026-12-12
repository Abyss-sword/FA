package model;

import util.LanguageManager;

/**
 * 训练动作类型
 */
public enum ExerciseType {
    WEIGHTED("负重动作"),
    BODYWEIGHT("自重动作");

    private final String description;

    ExerciseType(String description) {
        this.description = description;
    }

    public String getDescription() {
        LanguageManager langManager = LanguageManager.getInstance();
        String key = "exercise.type." + this.name().toLowerCase();
        String localized = langManager.getString(key);
        // 如果找不到资源键，返回默认描述
        return localized != null && !localized.equals(key) ? localized : description;
    }
}