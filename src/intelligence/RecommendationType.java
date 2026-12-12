package intelligence;

/**
 * 建议类型：进阶与负荷/恢复分开生成，UI 可按类型分组展示，互不冒充。
 */
public enum RecommendationType {
    /** 动作进阶建议（ALG-02）。 */
    PROGRESSION("进阶建议"),
    /** 训练负荷/恢复提示（ALG-03）。 */
    LOAD_RECOVERY("负荷/恢复提示");

    private final String description;

    RecommendationType(String description) {
        this.description = description;
    }

    public String getDescription() {
        return description;
    }
}
