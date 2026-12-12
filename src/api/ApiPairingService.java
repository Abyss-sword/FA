package api;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

/** 一次性配对码：本机显示，手机提交；短 TTL、有限尝试次数、成功后立即失效。 */
public final class ApiPairingService {

    private static final char[] ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * 一次性配对码；3.4-A 起附带配对目标工作区（旧调用方可用两参构造器）。
     *
     * <p>桌面端 QR/状态展示带上 workspaceId/workspaceName，手机提交配对时可回传
     * {@code workspaceId} 供服务端校验，避免扫到另一工作区的旧二维码。</p>
     */
    public record PairingCode(String code, Instant expiresAt, String workspaceId,
                              String workspaceName) {

        public PairingCode(String code, Instant expiresAt) {
            this(code, expiresAt, null, null);
        }
    }

    private final ApiDeviceTokenStore tokens;
    private final Duration ttl;
    private final int maxAttempts;
    private final Duration tokenTtl;
    private String activeCode;
    private Instant expiresAt;
    private int failedAttempts;

    public ApiPairingService(ApiDeviceTokenStore tokens, Duration ttl, int maxAttempts) {
        this(tokens, ttl, maxAttempts, Duration.ofDays(30));
    }

    public ApiPairingService(ApiDeviceTokenStore tokens, Duration ttl, int maxAttempts,
                             Duration tokenTtl) {
        this.tokens = tokens;
        this.ttl = ttl == null ? Duration.ofMinutes(5) : ttl;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.tokenTtl = tokenTtl == null ? Duration.ofDays(30) : tokenTtl;
    }

    /** 本机发起配对，返回只显示一次/限时的配对码。 */
    public synchronized PairingCode start() {
        StringBuilder code = new StringBuilder(10);
        for (int i = 0; i < 10; i++) {
            code.append(ALPHABET[RANDOM.nextInt(ALPHABET.length)]);
        }
        activeCode = code.toString();
        expiresAt = Instant.now().plus(ttl);
        failedAttempts = 0;
        return new PairingCode(activeCode, expiresAt, tokens.workspaceId(), tokens.workspaceName());
    }

    /** 手机提交配对码；成功后令牌只返回一次。 */
    public synchronized ApiDeviceTokenStore.IssuedToken pair(String code, String deviceName) {
        if (activeCode == null || expiresAt == null || Instant.now().isAfter(expiresAt)) {
            activeCode = null;
            throw new PairingException("配对码不存在或已过期");
        }
        if (failedAttempts >= maxAttempts) {
            activeCode = null;
            throw new PairingException("配对尝试次数过多，请在本机重新生成配对码");
        }
        String normalized = code == null ? "" : code.trim().toUpperCase(Locale.ROOT).replace("-", "");
        if (!MessageDigest.isEqual(normalized.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                activeCode.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            failedAttempts++;
            if (failedAttempts >= maxAttempts) {
                activeCode = null;
            }
            throw new PairingException("配对码错误");
        }
        activeCode = null;
        expiresAt = null;
        return tokens.issue(deviceName, tokenTtl);
    }

    public synchronized boolean active() {
        return activeCode != null && expiresAt != null && Instant.now().isBefore(expiresAt);
    }

    /** 配对失败；不包含令牌/码内容。 */
    public static final class PairingException extends RuntimeException {
        public PairingException(String message) {
            super(message);
        }
    }
}
