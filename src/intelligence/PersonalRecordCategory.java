package intelligence;

/**
 * 个人纪录类别（ALG-01）：四类 PR 各有独立比较口径，不混算。
 */
public enum PersonalRecordCategory {
    /** 最大重量：仅负重工作组，kg。 */
    MAX_WEIGHT("最大重量"),
    /** 最多次数：同动作历史最多次数（不按重量归一，比较口径里注明）。 */
    MAX_REPS("最多次数"),
    /** 最高 e1RM：按 Epley/实测口径，附有效次数区间。 */
    MAX_E1RM("最高 e1RM"),
    /** 单次训练量：同一会话内该动作的负重量（kg）。 */
    SESSION_VOLUME("单次训练量");

    private final String description;

    PersonalRecordCategory(String description) {
        this.description = description;
    }

    public String getDescription() {
        return description;
    }
}
