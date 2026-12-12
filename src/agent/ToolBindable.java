package agent;

/**
 * 运行时绑定工具执行器的能力：网关在构造后把自身（带取消/预算检查）绑进来。
 *
 * <p>这样 {@link AgentRuntime#start} 的签名保持 {@code (AgentRequest, Consumer<AgentEvent>)}
 * 的纯数据契约，同时运行时的工具调用仍经过网关的权限与预算。</p>
 */
public interface ToolBindable {

    /** 绑定工具执行器；传 null 表示运行时回退到自己的只读 ToolRegistry。 */
    void bindToolExecutor(ToolExecutor executor);
}
