package api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** M5-1：一次性配对码、错误尝试与成功失效。 */
class ApiPairingServiceTest {

    @TempDir
    Path tempDir;

    private ApiPairingService service() {
        ApiDeviceTokenStore store = new ApiDeviceTokenStore(tempDir);
        return new ApiPairingService(store, Duration.ofMinutes(5), 3, Duration.ofHours(1));
    }

    @Test
    @DisplayName("正确配对码只可用一次，错误不消耗正确码但会累计失败")
    void pairOnceAndAttempts() {
        ApiPairingService pairing = service();
        ApiPairingService.PairingCode code = pairing.start();
        assertNotNull(code.code());
        assertEquals(10, code.code().length());
        assertThrows(ApiPairingService.PairingException.class,
                () -> pairing.pair("wrong", "Phone"));
        ApiDeviceTokenStore.IssuedToken issued = pairing.pair(code.code(), "Phone");
        assertTrue(issued.token().length() > 20);
        assertEquals("Phone", issued.device().name());
        assertThrows(ApiPairingService.PairingException.class,
                () -> pairing.pair(code.code(), "Phone"), "成功配对后码必须失效");
    }

    @Test
    @DisplayName("尝试次数超限后配对码失效")
    void tooManyAttemptsInvalidateCode() {
        ApiPairingService pairing = service();
        ApiPairingService.PairingCode code = pairing.start();
        for (int i = 0; i < 3; i++) {
            assertThrows(ApiPairingService.PairingException.class,
                    () -> pairing.pair("BADCODE", "Phone"));
        }
        assertThrows(ApiPairingService.PairingException.class,
                () -> pairing.pair(code.code(), "Phone"));
    }
}