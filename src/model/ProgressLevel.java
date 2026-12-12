package model;

import util.LanguageManager;

/**
 * 训练进度等级
 * 基于趋势分析评估训练进度，而非单次训练表现
 */
public enum ProgressLevel {
    STRONG_PROGRESS("强劲进步"),
    STEADY_PROGRESS("稳步进步"),
    STAGNATION("停滞"),
    REGRESSION("退步"),
    
    // 向后兼容的旧枚举值
    @Deprecated
    IMPROVING("进步中"),
    @Deprecated
    DECLINING("下降中"),
    @Deprecated
    STABLE("稳定");

    private final String description;

    ProgressLevel(String description) {
        this.description = description;
    }
    
    ProgressLevel() {
        this.description = "";
    }

    public String getDescription() {
        LanguageManager langManager = LanguageManager.getInstance();
        String key = "progress.level." + this.name().toLowerCase().replace("_", ".");
        String localized = langManager.getString(key);
        // 如果找不到资源键，返回默认描述
        return localized != null && !localized.equals(key) ? localized : description;
    }
    
    /**
     * 为了向后兼容，提供到旧枚举值的映射
     * @deprecated 使用新的进度分类，此方法仅用于兼容旧代码
     */
    @Deprecated
    public static ProgressLevel fromLegacy(String legacy) {
        // 映射旧的分类到新的分类
        if ("进步中".equals(legacy) || "IMPROVING".equals(legacy)) {
            return STEADY_PROGRESS;
        } else if ("下降中".equals(legacy) || "DECLINING".equals(legacy)) {
            return REGRESSION;
        } else {
            return STAGNATION;
        }
    }
}
