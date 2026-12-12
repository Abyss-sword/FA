package agent;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * AUTO 路由的生产包装：每个请求按共享语义选择运行时，显式模式/权限/费用设置仍由
 * {@link AgentRuntimeSelector} 决定；工具执行器（网关）绑定后透传给具体运行时。
 */
public final class AutoRoutingRuntime implements AgentRuntime, ToolBindable {

    private final ToolRegistry tools;
    private final Path dataDir;
    private final Map<String, AgentRuntime> active = new ConcurrentHashMap<>();
    private volatile ToolExecutor executor;
    private volatile AgentRuntimeSelector.Selection lastSelection;

    public AutoRoutingRuntime(ToolRegistry tools, Path dataDir) {
        this.tools = tools == null ? new ToolRegistry() : tools;
        this.dataDir = dataDir;
    }

    @Override
    public void bindToolExecutor(ToolExecutor value) {
        this.executor = value;
    }

    @Override
    public void start(AgentRequest request, Consumer<AgentEvent> sink) {
        if (request == null || sink == null) {
            throw new IllegalArgumentException("请求与事件接收器不能为空");
        }
        AgentRuntimeSelector.Selection selection = AgentRuntimeSelector.selectForMessage(
                tools, dataDir, request.userMessage());
        this.lastSelection = selection;
        AgentRuntime runtime = selection.runtime();
        if (runtime instanceof ToolBindable bindable && executor != null) {
            bindable.bindToolExecutor(executor);
        }
        active.put(request.sessionId(), runtime);
        try {
            runtime.start(request, sink);
        } finally {
            active.remove(request.sessionId());
        }
    }

    @Override
    public void cancel(String sessionId) {
        AgentRuntime runtime = active.remove(sessionId);
        if (runtime != null) {
            runtime.cancel(sessionId);
        }
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public String name() {
        return "AUTO";
    }

    /** 配置模式、实际运行模式与回退原因；优先用最近一次请求的真实选择。 */
    public AgentGateway.RuntimeStatus status() {
        AgentRuntimeSelector.Selection selection = lastSelection;
        if (selection == null) {
            selection = AgentRuntimeSelector.select(tools, dataDir);
        }
        boolean online = selection.runtime() instanceof OpenAiCompatibleRuntime;
        return new AgentGateway.RuntimeStatus(AgentRuntimeSelector.currentMode().name(),
                selection.runtime().name(), online, selection.reason());
    }
}
