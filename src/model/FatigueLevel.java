package model;

import util.LanguageManager;

/**
 * 疲劳等级
 */
public enum FatigueLevel {

    LOW("低疲劳"),
    MEDIUM("中等疲劳"),
    HIGH("高疲劳");

    private final String description;

    FatigueLevel(String description) {
        this.description = description;
    }

    public String getDescription() {
        LanguageManager langManager = LanguageManager.getInstance();
        String key = "fatigue.level." + this.name().toLowerCase();
        String localized = langManager.getString(key);
        // 如果找不到资源键，返回默认描述
        return localized != null && !localized.equals(key) ? localized : description;
    }
}