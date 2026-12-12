package model;

import util.LanguageManager;

/**
 * 训练伤病风险等级
 */
public enum InjuryRiskLevel {

    LOW("低风险"),
    MEDIUM("中等风险"),
    HIGH("高风险");

    private final String description;

    InjuryRiskLevel(String description) {
        this.description = description;
    }

    public String getDescription() {
        LanguageManager langManager = LanguageManager.getInstance();
        String key = "risk.level." + this.name().toLowerCase();
        String localized = langManager.getString(key);
        // 如果找不到资源键，返回默认描述
        return localized != null && !localized.equals(key) ? localized : description;
    }
}