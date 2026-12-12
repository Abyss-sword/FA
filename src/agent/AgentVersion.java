package agent;

/**
 * M4 Agent 核心的版本常量。
 *
 * <p>Agent 事件、工具结果与审计都携带版本号，方便回溯“这条建议/工具结果由哪一版权限与契约产生”。
 * Pi runtime 目前只有 M0 PoC，Java 侧不以任何方式声称它可用。</p>
 */
public final class AgentVersion {

    /** 本包（Agent 核心）版本；Java 侧权威实现，不含 Pi 生产接入。 */
    public static final String AGENT_CORE = "M4-AGENT-CORE v1";

    /** 工具契约版本（名称/参数/返回信封结构）。 */
    public static final String TOOL_CONTRACT = "M4-AGENT-TOOLS v1";

    /** 记忆表结构版本（schema v11）。 */
    public static final String MEMORY_STORE = "M4-AGENT-MEMORY v1";

    private AgentVersion() {
    }
}
