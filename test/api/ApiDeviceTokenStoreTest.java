package api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** M5-1：设备令牌只存哈希、过期/撤销、重启后校验。 */
class ApiDeviceTokenStoreTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("令牌明文不落盘；重启后仍可用；撤销后失效")
    void issueValidatePersistRevoke() throws Exception {
        ApiDeviceTokenStore store = new ApiDeviceTokenStore(tempDir);
        ApiDeviceTokenStore.IssuedToken issued = store.issue("Pixel", Duration.ofHours(1));
        assertTrue(issued.token().length() >= 40);
        assertTrue(store.validate(issued.token()).isPresent());
        String json = Files.readString(store.file());
        assertFalse(json.contains(issued.token()), "令牌明文不能落盘");
        assertTrue(json.contains("tokenHash"));

        ApiDeviceTokenStore reloaded = new ApiDeviceTokenStore(tempDir);
        assertTrue(reloaded.validate(issued.token()).isPresent(), "重启后令牌仍可用");
        assertTrue(reloaded.revoke(issued.device().id()));
        assertTrue(reloaded.validate(issued.token()).isEmpty(), "撤销后必须失效");
        assertFalse(reloaded.revoke("unknown"));
    }

    @Test
    @DisplayName("过期令牌失效；不同设备令牌不同")
    void expiryAndUniqueness() {
        ApiDeviceTokenStore store = new ApiDeviceTokenStore(tempDir);
        ApiDeviceTokenStore.IssuedToken a = store.issue("A", Duration.ofSeconds(1));
        ApiDeviceTokenStore.IssuedToken b = store.issue("B", Duration.ofDays(1));
        assertNotEquals(a.token(), b.token());
        assertTrue(store.validate(a.token()).isPresent());
        ApiDeviceTokenStore.IssuedToken expired = store.issue("Expired", Duration.ZERO);
        assertTrue(store.validate(expired.token()).isEmpty());
        assertEquals(3, store.list().size());
        assertTrue(store.revokeAll() >= 2);
        assertTrue(store.validate(b.token()).isEmpty());
    }
}
