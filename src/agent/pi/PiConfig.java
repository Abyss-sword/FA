package agent.pi;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pi 侧车配置。默认关闭；只有显式配置命令/脚本且 enabled=true 才可用。
 *
 * <p>生产建议：node 使用绝对路径 + agent-sidecar/dist/main.js；命令/工作目录/HOME 均在应用控制下。
 * 本类不做网络/Key 处理，真实模型 Key 只能由侧车环境注入，且默认不启用 real 模式。</p>
 *
 * @param enabled          是否启用（默认 false；全部生产闸门通过前保持关闭）
 * @param command          启动命令（不含 shell；按列表直接传给 ProcessBuilder）
 * @param workDir          侧车专用工作目录（须在应用数据目录内）
 * @param agentDir         侧车 agent 资源目录（须在应用数据目录内）
 * @param handshakeTimeoutMs 握手超时
 * @param heartbeatTimeoutMs 心跳静默超时
 * @param extraEnv         额外白名单环境变量（不含 Key 时由部署方显式注入）
 * @param supervisor       Windows Job Object 监督器（可空）；非空时实际启动 [supervisor, "--", command...]
 */
public record PiConfig(boolean enabled, List<String> command, Path workDir, Path agentDir,
                       long handshakeTimeoutMs, long heartbeatTimeoutMs, Map<String, String> extraEnv,
                       Path supervisor) {

    public PiConfig {
        command = command == null ? List.of() : List.copyOf(command);
        handshakeTimeoutMs = Math.max(1_000L, handshakeTimeoutMs);
        heartbeatTimeoutMs = Math.max(1_000L, heartbeatTimeoutMs);
        extraEnv = extraEnv == null ? Map.of() : Map.copyOf(extraEnv);
    }

    /** 兼容无监督器配置。 */
    public PiConfig(boolean enabled, List<String> command, Path workDir, Path agentDir,
                    long handshakeTimeoutMs, long heartbeatTimeoutMs, Map<String, String> extraEnv) {
        this(enabled, command, workDir, agentDir, handshakeTimeoutMs, heartbeatTimeoutMs, extraEnv, null);
    }

    /** 默认关闭配置。 */
    public static PiConfig disabled() {
        return new PiConfig(false, List.of(), null, null, 15_000L, 20_000L, Map.of(), null);
    }

    /**
     * 从环境读取（默认关闭）：
     * PI_SIDECAR_ENABLED=1、PI_SIDECAR_NODE、PI_SIDECAR_SCRIPT、PI_SIDECAR_WORKDIR、PI_SIDECAR_AGENT_DIR。
     *
     * <p>白名单透传给侧车的变量与 agent-sidecar/src/provider.ts、src/main.ts 实际读取的保持一致：
     * PI_SIDECAR_MODEL_MODE、PI_SIDECAR_OPENAI_BASE_URL、PI_SIDECAR_OPENAI_MODEL、
     * PI_SIDECAR_OPENAI_API_KEY、PI_SIDECAR_APPCONTAINER_PROFILE。其余环境变量不继承。</p>
     */
    public static PiConfig fromEnvironment(Path dataDir) {
        return fromEnvironment(dataDir, System.getenv());
    }

    /** 可测试重载：显式传入环境映射，便于验证白名单透传而不依赖进程环境。 */
    static PiConfig fromEnvironment(Path dataDir, Map<String, String> source) {
        String enabled = source.get("PI_SIDECAR_ENABLED");
        if (!"1".equals(enabled) && !"true".equalsIgnoreCase(enabled)) {
            return disabled();
        }
        Path production = Path.of("agent-sidecar", "production").toAbsolutePath();
        String defaultNode = Files.isRegularFile(production.resolve("node.exe"))
                ? production.resolve("node.exe").toString() : "node";
        String defaultScript = Files.isRegularFile(production.resolve("app").resolve("dist")
                .resolve("main.js")) ? production.resolve("app").resolve("dist").resolve("main.js")
                .toString() : "agent-sidecar/dist/main.js";
        String node = source.getOrDefault("PI_SIDECAR_NODE", defaultNode);
        String script = source.getOrDefault("PI_SIDECAR_SCRIPT", defaultScript);
        Path scriptPath = Path.of(script).toAbsolutePath();
        Path work = parsePath(source.get("PI_SIDECAR_WORKDIR"),
                dataDir == null ? Path.of(".") : dataDir.resolve("pi-sidecar/work"));
        Path agent = parsePath(source.get("PI_SIDECAR_AGENT_DIR"), work.resolve("agent-home"));
        Map<String, String> env = new LinkedHashMap<>();
        for (String key : List.of("PI_SIDECAR_MODEL_MODE", "PI_SIDECAR_OPENAI_BASE_URL",
                "PI_SIDECAR_OPENAI_MODEL", "PI_SIDECAR_OPENAI_API_KEY",
                "PI_SIDECAR_APPCONTAINER_PROFILE")) {
            String value = source.get(key);
            if (value != null && !value.isBlank()) {
                env.put(key, value.trim());
            }
        }
        Path supervisor = parsePath(source.get("PI_SIDECAR_SUPERVISOR"), null);
        if (supervisor == null) {
            Path bundled = Path.of("agent-sidecar", "production", "fa-pi-supervisor.exe")
                    .toAbsolutePath();
            supervisor = Files.isRegularFile(bundled) ? bundled : null;
        }
        return new PiConfig(true, List.of(node, scriptPath.toString()), work, agent,
                15_000L, 20_000L, env, supervisor);
    }

    private static Path parsePath(String raw, Path fallback) {
        return raw == null || raw.isBlank() ? fallback : Path.of(raw.trim()).toAbsolutePath();
    }

    /** 命令是否可启动（脚本/可执行文件存在）；不发网络请求。 */
    public boolean isRunnable() {
        if (!enabled || command.isEmpty()) {
            return false;
        }
        if (supervisor != null && !Files.isRegularFile(supervisor)) {
            return false;
        }
        String first = command.get(0);
        Path firstPath = Path.of(first);
        if (first.contains("/") || first.contains("\\")) {
            if (!Files.isRegularFile(firstPath)) {
                return false;
            }
        }
        if (command.size() > 1) {
            Path script = Path.of(command.get(1));
            if ((script.toString().endsWith(".js") || script.toString().endsWith(".mjs"))
                    && !Files.isRegularFile(script)) {
                return false;
            }
        }
        return true;
    }

    /** 是否由用户/部署方显式确认接受未验证的生产闸门（AppContainer/签名尚未通过）。 */
    public boolean productionAcknowledged() {
        String ack = System.getenv("PI_SIDECAR_PRODUCTION_ACK");
        return "1".equals(ack) || "true".equalsIgnoreCase(ack);
    }

    /** 实际启动命令：有监督器时经其 Job Object 启动，否则直接启动。 */
    public List<String> launchCommand() {
        if (supervisor == null) {
            return command;
        }
        List<String> wrapped = new ArrayList<>();
        wrapped.add(supervisor.toString());
        String appContainerProfile = appContainerProfile();
        if (appContainerProfile != null) {
            wrapped.add("--appcontainer");
            wrapped.add(appContainerProfile);
        }
        wrapped.add("--");
        wrapped.addAll(command);
        return List.copyOf(wrapped);
    }

    /** 已配置的 AppContainer profile（需先运行 setup-appcontainer.ps1）。 */
    public String appContainerProfile() {
        String value = extraEnv.get("PI_SIDECAR_APPCONTAINER_PROFILE");
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** 是否请求 AppContainer 隔离。 */
    public boolean usesAppContainer() {
        return usesSupervisor() && appContainerProfile() != null;
    }

    /** 是否启用 Job Object 进程树隔离。 */
    public boolean usesSupervisor() {
        return supervisor != null && Files.isRegularFile(supervisor);
    }

    /** 进程环境白名单：不继承用户 PATH/Key/代理等。 */
    public Map<String, String> processEnvironment() {
        Map<String, String> env = new LinkedHashMap<>();
        for (String key : List.of("SystemRoot", "SystemDrive", "windir")) {
            String value = System.getenv(key);
            if (value != null && !value.isBlank()) {
                env.put(key, value);
            }
        }
        if (workDir != null) {
            // HOME/USERPROFILE/TEMP 均指向侧车专用沙箱，避免发现或写入用户 ~/.pi / 临时目录。
            Path home = workDir.resolve("home-sandbox");
            Path tmp = workDir.resolve("tmp");
            env.put("HOME", home.toString());
            env.put("USERPROFILE", home.toString());
            env.put("TEMP", tmp.toString());
            env.put("TMP", tmp.toString());
            env.put("PI_SIDECAR_WORKDIR", workDir.toString());
        }
        if (agentDir != null) {
            env.put("PI_SIDECAR_AGENT_DIR", agentDir.toString());
        }
        env.putAll(extraEnv);
        return env;
    }
}
