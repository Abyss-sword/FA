package ui.shell;

/**
 * 3.2 应用壳层的一级页面。
 *
 * <p>导航顺序即用户任务顺序：今日（行动）→ 训练（工作）→ 饮食 / 进展（结果）→ AI 教练（判断）。
 * 页面 id 同时用于 {@code MainView.showPage(String)} 与 AI 动作桥的 open_feature。
 */
public enum AppPage {

    TODAY("today", "tab.today"),
    TRAINING("training", "tab.training"),
    DIET("diet", "tab.diet"),
    PROGRESS("progress", "tab.progress"),
    COACH("coach", "tab.coach");

    private final String id;
    private final String titleKey;

    AppPage(String id, String titleKey) {
        this.id = id;
        this.titleKey = titleKey;
    }

    /** 稳定 id（小写英文）。 */
    public String id() {
        return id;
    }

    /** 导航文本的 i18n key。 */
    public String titleKey() {
        return titleKey;
    }

    /** 在导航中的顺序，也是 Ctrl+1..5 与持久化 LAST_VIEW 的下标。 */
    public int index() {
        return ordinal();
    }

    /** 按 id 解析；未知返回 null（调用方忽略）。 */
    public static AppPage fromId(String id) {
        if (id == null) {
            return null;
        }
        String key = id.trim().toLowerCase(java.util.Locale.ROOT);
        for (AppPage page : values()) {
            if (page.id.equals(key)) {
                return page;
            }
        }
        return null;
    }
}
