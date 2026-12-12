package agent;

import java.util.function.Consumer;

/**
 * Agent 运行时（Java 侧权威，可替换实现）。
 *
 * <p>当前实现：</p>
 * <ul>
 *   <li>{@link LegacyOfflineRuntime}：无 Key/无网络可用，本地规则确定性输出；</li>
 *   <li>{@link OpenAiCompatibleRuntime}：仅当用户已在设置中启用现有 OpenAI 兼容接口时可用，
 *       复用既有阻塞调用（明确不是真流式）；</li>
 * </ul>
 *
 * <p>M4.5 起新增 {@code agent.pi.PiSidecarRuntime}（独立 agent-sidecar 模块）：默认关闭，
 * 仅显式环境闸门 + 生产验收通过后才可启用；真实模型与 Windows OS 级隔离仍未验证。</p>
 *
 * <p>实现约定：事件必须带 request.sessionId()；运行结束必须发出 DONE 或 ERROR；
 * 取消后不得再发出 DELTA/DONE，也不得写任何业务数据（提案写入同样被网关拒绝）。</p>
 */
public interface AgentRuntime {

    /**
     * 启动一次运行；允许同步（在当前线程跑完）或异步（由网关的 Executor 决定）。
     *
     * @param request 纯数据请求（sessionId 已由网关补齐）
     * @param sink    事件接收器；实现必须保证同一运行的 START 最先、终态事件最后
     */
    void start(AgentRequest request, Consumer<AgentEvent> sink);

    /** 取消指定会话；重复取消幂等。 */
    void cancel(String sessionId);

    /** 当前环境下该运行时是否可用（不发起网络请求）。 */
    boolean available();

    /** 运行时名称（写入审计 START 事件的负载）。 */
    default String name() {
        return getClass().getSimpleName();
    }
}
