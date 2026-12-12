package model;

import util.LanguageManager;

/**
 * 训练强度等级
 */
public enum IntensityZone {
    LIGHT("轻度"),
    MEDIUM("中度"),
    HEAVY("重度");

    private final String description;

    IntensityZone(String description) {
        this.description = description;
    }

    public String getDescription() {
        LanguageManager langManager = LanguageManager.getInstance();
        String key = "intensity.zone." + this.name().toLowerCase();
        String localized = langManager.getString(key);
        // 如果找不到资源键，返回默认描述
        return localized != null && !localized.equals(key) ? localized : description;
    }
}