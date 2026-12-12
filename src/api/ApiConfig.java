package api;

import application.identity.WorkspaceContext;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 本地 API 配置：HTTPS 证书、绑定地址、允许的局域网来源、令牌/配对策略。
 *
 * <p>3.4-A 起额外携带启动时的工作区绑定（{@code workspaceId/workspaceName}，可空）：
 * 由 {@link #bindCurrentWorkspace()} 在启动时从 {@link WorkspaceContext#current()} 读取；
 * 显式配置优先，上下文为空（测试/headless/legacy 兼容模式）时保持 3.3 行为。</p>
 */
public record ApiConfig(String bindAddress, int port, Path keyStorePath, char[] storePassword,
                        char[] keyPassword, List<String> allowedRemoteCidrs, Duration pairingTtl,
                        Duration tokenTtl, int maxPairAttempts, int maxHistoryDays,
                        String workspaceId, String workspaceName) {

    public static final String DEFAULT_BIND = "127.0.0.1";
    public static final int DEFAULT_PORT = 47831;

    public ApiConfig {
        bindAddress = bindAddress == null || bindAddress.isBlank() ? DEFAULT_BIND : bindAddress.trim();
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("端口必须在 0..65535");
        }
        Objects.requireNonNull(keyStorePath, "HTTPS keystore 不能为空；API 不允许明文 HTTP");
        storePassword = storePassword == null ? new char[0] : storePassword.clone();
        keyPassword = keyPassword == null || keyPassword.length == 0 ? storePassword.clone() : keyPassword.clone();
        allowedRemoteCidrs = allowedRemoteCidrs == null ? List.of()
                : List.copyOf(allowedRemoteCidrs.stream().filter(s -> s != null && !s.isBlank())
                        .map(String::trim).toList());
        pairingTtl = pairingTtl == null ? Duration.ofMinutes(5) : pairingTtl;
        tokenTtl = tokenTtl == null ? Duration.ofDays(30) : tokenTtl;
        maxPairAttempts = Math.max(1, Math.min(maxPairAttempts, 20));
        maxHistoryDays = Math.max(1, Math.min(maxHistoryDays, 90));
        workspaceId = normalize(workspaceId);
        workspaceName = normalize(workspaceName);
        if (!loopback(bindAddress) && allowedRemoteCidrs.isEmpty()) {
            throw new IllegalArgumentException("绑定非回环地址时必须配置 allowedRemoteCidrs（局域网白名单）");
        }
    }

    /** 兼容 3.3 调用方：不绑定工作区（旧行为）。 */
    public ApiConfig(String bindAddress, int port, Path keyStorePath, char[] storePassword,
                     char[] keyPassword, List<String> allowedRemoteCidrs, Duration pairingTtl,
                     Duration tokenTtl, int maxPairAttempts, int maxHistoryDays) {
        this(bindAddress, port, keyStorePath, storePassword, keyPassword, allowedRemoteCidrs,
                pairingTtl, tokenTtl, maxPairAttempts, maxHistoryDays, null, null);
    }

    public boolean isLoopbackBind() {
        return loopback(bindAddress);
    }

    public boolean workspaceBound() {
        return workspaceId != null;
    }

    /** 复制配置并显式绑定工作区；用于启动方覆盖/测试。 */
    public ApiConfig withWorkspace(String workspaceId, String workspaceName) {
        return new ApiConfig(bindAddress, port, keyStorePath, storePassword, keyPassword,
                allowedRemoteCidrs, pairingTtl, tokenTtl, maxPairAttempts, maxHistoryDays,
                workspaceId, workspaceName);
    }

    /**
     * 启动时把 {@link WorkspaceContext#current()} 的工作区绑定到本配置。
     *
     * <p>已有显式 workspaceId 时原样返回（不覆盖调用方显式配置）；上下文为空
     * （单测/headless/legacy 兼容）时也原样返回，保持旧行为。</p>
     */
    public ApiConfig bindCurrentWorkspace() {
        if (workspaceId != null) {
            return this;
        }
        WorkspaceContext context = WorkspaceContext.current();
        if (context == null || context.workspaceId() == null) {
            return this;
        }
        String name = context.workspace() == null ? null : context.workspace().displayName();
        return withWorkspace(context.workspaceId(), name);
    }

    private static boolean loopback(String bindAddress) {
        return "127.0.0.1".equals(bindAddress) || "localhost".equalsIgnoreCase(bindAddress)
                || "::1".equals(bindAddress);
    }

    /** 远端地址是否允许访问；回环始终允许，非回环必须匹配白名单（精确 IP 或 IPv4 CIDR）。 */
    public boolean remoteAllowed(String remoteAddress) {
        if (remoteAddress == null || remoteAddress.isBlank()) {
            return false;
        }
        String ip = remoteAddress.trim();
        if ("127.0.0.1".equals(ip) || "::1".equals(ip) || "0:0:0:0:0:0:0:1".equals(ip)) {
            return true;
        }
        for (String rule : allowedRemoteCidrs) {
            if (matches(rule, ip)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matches(String rule, String ip) {
        if (!rule.contains("/")) {
            return rule.equals(ip);
        }
        String[] parts = rule.split("/", 2);
        byte[] network = ipv4(parts[0]);
        byte[] address = ipv4(ip);
        if (network == null || address == null) {
            return false;
        }
        int bits;
        try {
            bits = Integer.parseInt(parts[1]);
        } catch (NumberFormatException invalid) {
            return false;
        }
        if (bits < 0 || bits > 32) {
            return false;
        }
        int valueNetwork = toInt(network);
        int valueAddress = toInt(address);
        int mask = bits == 0 ? 0 : 0xFFFFFFFF << (32 - bits);
        return (valueNetwork & mask) == (valueAddress & mask);
    }

    private static byte[] ipv4(String value) {
        String[] parts = value.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        byte[] result = new byte[4];
        try {
            for (int i = 0; i < 4; i++) {
                int piece = Integer.parseInt(parts[i]);
                if (piece < 0 || piece > 255) {
                    return null;
                }
                result[i] = (byte) piece;
            }
            return result;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private static int toInt(byte[] bytes) {
        return ((bytes[0] & 0xFF) << 24) | ((bytes[1] & 0xFF) << 16)
                | ((bytes[2] & 0xFF) << 8) | (bytes[3] & 0xFF);
    }

    /** 从环境读取部署配置；默认回环 + 数据目录 api/api.p12；证书缺失由启动方明确报错。 */
    public static ApiConfig fromEnvironment(Path dataDir) {
        String bind = env("FA_API_BIND", DEFAULT_BIND);
        int port = parseInt(env("FA_API_PORT", String.valueOf(DEFAULT_PORT)), DEFAULT_PORT);
        String keyStoreText = env("FA_API_KEYSTORE",
                dataDir.toAbsolutePath().normalize().resolve("api").resolve("api.p12").toString());
        char[] password = env("FA_API_KEYSTORE_PASSWORD", "").toCharArray();
        List<String> allow = new ArrayList<>();
        for (String item : env("FA_API_ALLOWED_CIDRS", "").split(",")) {
            if (!item.isBlank()) allow.add(item.trim());
        }
        return new ApiConfig(bind, port, Path.of(keyStoreText), password, password, allow,
                Duration.ofMinutes(5), Duration.ofDays(30), 5,
                parseInt(env("FA_API_MAX_HISTORY_DAYS", "30"), 30));
    }

    private static String env(String key, String fallback) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static int parseInt(String value, int fallback) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException invalid) {
            return fallback;
        }
    }

    /** 认证/日志安全摘要；不包含密码或证书路径内容。 */
    public String auditSummary() {
        return "bind=" + bindAddress + ":" + port + " allowlist=" + allowedRemoteCidrs.size()
                + " tokenTtl=" + tokenTtl + " workspace=" + (workspaceId == null ? "unbound" : workspaceId);
    }

    private static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
