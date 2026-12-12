package agent;

/**
 * 运行时执行白名单工具的唯一入口。
 *
 * <p>生产路径上由 {@link AgentGateway} 实现：先检查取消/预算，再委托 {@link ToolRegistry}
 * 做策略、参数校验与审计。运行时不得绕过该入口直接写业务数据。</p>
 */
@FunctionalInterface
public interface ToolExecutor {

    /**
     * 执行一次工具调用。
     *
     * @param sessionId 会话 id（取消与审计关联）
     * @param toolName  工具名
     * @param argsJson  参数 JSON（必须为对象；空串按空对象处理）
     * @return 工具结果（失败也返回结果对象，不向模型抛堆栈）
     */
    ToolResult invoke(String sessionId, String toolName, String argsJson);
}
