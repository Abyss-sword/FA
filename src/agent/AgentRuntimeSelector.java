package agent;

import agent.pi.PiConfig;
import agent.pi.PiSidecarRuntime;
import service.AiAnalysisService;
import util.AppPreferences;

import java.nio.file.Path;

/** 统一运行时选择：AUTO/离线/在线/Pi；Pi 默认关闭且必须显式生产确认。 */
public final class AgentRuntimeSelector {

    /** 偏好键；AUTO/OFFLINE/ONLINE/PI。 */
    public static final String PREF_RUNTIME_MODE = "agent.runtime.mode";
    /** AUTO 模式是否允许自动进入在线/Pi（可能产生费用）。默认 false。 */
    public static final String PREF_AUTO_ALLOW_PAID = "agent.runtime.auto.allowPaid";

    public record Selection(AgentRuntime runtime, AgentRuntimeMode requested, String reason) {
    }

    private AgentRuntimeSelector() {
    }

    public static AgentRuntimeMode currentMode() {
        return AgentRuntimeMode.parse(
                AppPreferences.getString(PREF_RUNTIME_MODE, AgentRuntimeMode.AUTO.name()));
    }

    public static boolean autoPaidAllowed() {
        return AppPreferences.getBoolean(PREF_AUTO_ALLOW_PAID, false);
    }

    public static Selection select(ToolRegistry registry, Path dataDir) {
        AgentRuntimeMode mode = currentMode();
        return switch (mode) {
            case OFFLINE -> new Selection(new LegacyOfflineRuntime(registry), mode,
                    "用户选择离线运行时");
            case ONLINE -> onlineOrOffline(registry, mode);
            case PI -> piOrFallback(registry, dataDir);
            case AUTO -> onlineOrOffline(registry, mode);
        };
    }

    private static Selection onlineOrOffline(ToolRegistry registry, AgentRuntimeMode requested) {
        if (AiAnalysisService.isConfigured()) {
            return new Selection(new OpenAiCompatibleRuntime(registry, new ContextBuilder(registry)),
                    requested, "已配置在线模型");
        }
        return new Selection(new LegacyOfflineRuntime(registry), requested,
                "未配置在线模型，使用离线规则");
    }

    /**
     * 按用户问题推荐并选择运行时（仅 AUTO 模式生效；显式模式始终尊重用户选择）。
     *
     * <p>策略只做推荐，不绕过显式配置、付费授权或 Pi 生产闸门。</p>
     *
     * <p><b>接入状态：</b>当前 UI 入口 {@link #select(ToolRegistry, Path)} 有意不调用本方法——
     * 在设置页提供 AUTO 路由开关与 Pi 知情同意之前，AUTO 模式固定走在线/离线，
     * 不会自动启用默认关闭的 Pi。本方法保留为 API 供后续开关接线，调用方必须保证
     * {@code PI_SIDECAR_PRODUCTION_ACK} 等闸门不被绕过。</p>
     */
    public static Selection selectForMessage(ToolRegistry registry, Path dataDir, String message) {
        AgentRuntimeMode mode = currentMode();
        if (mode != AgentRuntimeMode.AUTO) {
            return select(registry, dataDir);
        }
        model.TrainingPlan plan = null;
        try {
            plan = registry.loadPlan(null, false);
        } catch (RuntimeException ignored) {
            // 无计划时仍可分类（动作实体为空）
        }
        agent.understanding.QueryUnderstanding understanding =
                agent.understanding.QueryUnderstanding.analyze(message, plan, java.time.LocalDate.now());
        agent.understanding.TaskComplexity complexity =
                agent.understanding.TaskComplexityClassifier.classify(understanding);
        boolean online = AiAnalysisService.isConfigured();
        PiConfig piConfig = PiConfig.fromEnvironment(dataDir);
        boolean pi = piConfig.isRunnable() && piConfig.productionAcknowledged();
        agent.understanding.RuntimeRoutingPolicy.Recommendation recommendation =
                agent.understanding.RuntimeRoutingPolicy.recommend(complexity, online, pi);
        if (recommendation.route() != agent.understanding.RuntimeRoutingPolicy.Route.OFFLINE
                && !autoPaidAllowed()) {
            recommendation = new agent.understanding.RuntimeRoutingPolicy.Recommendation(
                    agent.understanding.RuntimeRoutingPolicy.Route.OFFLINE,
                    "AUTO 未允许付费运行时，保持离线（可在 AI 设置中显式开启）");
        }
        return switch (recommendation.route()) {
            case PI_TOOL -> new Selection(new PiSidecarRuntime(piConfig, registry,
                    new ContextBuilder(registry)), mode, recommendation.reason());
            case ONLINE_TOOL -> new Selection(new OpenAiCompatibleRuntime(registry,
                    new ContextBuilder(registry)), mode, recommendation.reason());
            case OFFLINE -> new Selection(new LegacyOfflineRuntime(registry), mode,
                    recommendation.reason());
        };
    }

    private static Selection piOrFallback(ToolRegistry registry, Path dataDir) {
        PiConfig config = PiConfig.fromEnvironment(dataDir);
        if (!config.productionAcknowledged()) {
            return new Selection(new LegacyOfflineRuntime(registry), AgentRuntimeMode.PI,
                    "Pi 未通过生产闸门/未显式确认，拒绝启用，回退离线");
        }
        if (!config.isRunnable()) {
            return new Selection(new LegacyOfflineRuntime(registry), AgentRuntimeMode.PI,
                    "Pi 侧车不可运行，回退离线");
        }
        return new Selection(new PiSidecarRuntime(config, registry, new ContextBuilder(registry)),
                AgentRuntimeMode.PI, "Pi 显式启用并通过生产确认");
    }
}
