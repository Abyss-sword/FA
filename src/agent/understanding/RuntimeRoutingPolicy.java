package agent.understanding;

/**
 * Runtime 路由策略：按任务复杂度给出推荐，不改变用户显式选择与安全闸门。
 *
 * <p>策略只负责"推荐"，真正启动哪个运行时仍由 AgentRuntimeSelector 的显式模式/
 * 配置决定；这是为了避免自动切换导致费用或权限边界不可预期。</p>
 */
public final class RuntimeRoutingPolicy {

    /** 推荐路由。 */
    public enum Route {
        OFFLINE,
        ONLINE_TOOL,
        PI_TOOL
    }

    public record Recommendation(Route route, String reason) {
    }

    private RuntimeRoutingPolicy() {
    }

    public static Recommendation recommend(TaskComplexity complexity, boolean onlineConfigured,
                                           boolean piAvailable) {
        TaskComplexity value = complexity == null ? TaskComplexity.SIMPLE : complexity;
        return switch (value) {
            case SIMPLE -> new Recommendation(Route.OFFLINE,
                    "单步事实查询用确定性离线路由，成本为 0 且可复现");
            case STANDARD -> onlineConfigured
                    ? new Recommendation(Route.ONLINE_TOOL,
                    "多工具/明确窗口任务优先在线工具循环；离线仍可回退")
                    : new Recommendation(Route.OFFLINE, "未配置在线模型，使用离线路由");
            case COMPLEX -> piAvailable
                    ? new Recommendation(Route.PI_TOOL,
                    "多意图/比较/歧义任务优先 Pi（隔离运行 + 工具代理）")
                    : onlineConfigured
                    ? new Recommendation(Route.ONLINE_TOOL,
                    "Pi 不可用，退到在线工具循环")
                    : new Recommendation(Route.OFFLINE,
                    "Pi/在线均不可用，保持离线并标注能力边界");
        };
    }
}
