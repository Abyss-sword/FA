package api;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** M5-1：绑定/局域网白名单与 HTTP 禁用。 */
class ApiConfigTest {

    @Test
    @DisplayName("默认回环；非回环必须显式白名单；CIDR 匹配")
    void bindAndCidr() {
        ApiConfig loopback = config("127.0.0.1", List.of());
        assertTrue(loopback.isLoopbackBind());
        assertTrue(loopback.remoteAllowed("127.0.0.1"));
        assertFalse(loopback.remoteAllowed("192.168.1.10"));

        assertThrows(IllegalArgumentException.class, () -> config("0.0.0.0", List.of()),
                "非回环绑定未配置白名单必须拒绝");
        ApiConfig lan = config("0.0.0.0", List.of("192.168.1.0/24", "10.0.0.5"));
        assertTrue(lan.remoteAllowed("192.168.1.20"));
        assertTrue(lan.remoteAllowed("10.0.0.5"));
        assertFalse(lan.remoteAllowed("192.168.2.20"));
    }

    private static ApiConfig config(String bind, List<String> allow) {
        return new ApiConfig(bind, 0, Path.of("target/test-api-keystore.p12"),
                "changeit".toCharArray(), "changeit".toCharArray(), allow,
                Duration.ofMinutes(5), Duration.ofHours(1), 5, 30);
    }
}
