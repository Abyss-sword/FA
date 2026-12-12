package agent;

/** 运行时选择模式（用户可配置；默认 AUTO，Pi 需显式 PI + 生产确认）。 */
public enum AgentRuntimeMode {
    AUTO,
    OFFLINE,
    ONLINE,
    PI;

    public static AgentRuntimeMode parse(String value) {
        if (value == null || value.isBlank()) {
            return AUTO;
        }
        try {
            return valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            return AUTO;
        }
    }
}
