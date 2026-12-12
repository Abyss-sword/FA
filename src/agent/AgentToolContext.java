package agent;

import storage.Database;

/** 工具调用上下文：档案、计划与运行级数据授权（由网关补齐，模型不能伪造）。 */
public record AgentToolContext(String profileId, String planName, AgentDataGrant dataGrant) {

    public AgentToolContext(String profileId, String planName) {
        this(profileId, planName, null);
    }

    public AgentToolContext {
        profileId = profileId == null || profileId.isBlank()
                ? Database.DEFAULT_PROFILE_ID : profileId.trim();
        planName = planName == null || planName.isBlank() ? null : planName.trim();
    }

    /** 默认档案 + 自动选择计划 + 无运行级授权（仅测试/内部直调）。 */
    public static AgentToolContext defaults() {
        return new AgentToolContext(Database.DEFAULT_PROFILE_ID, null, null);
    }
}
