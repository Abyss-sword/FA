package cloud;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.cloud.CloudTokens;
import application.cloud.api.CloudApiClient;
import application.cloud.oidc.OidcClient;
import org.junit.jupiter.api.Test;

class RedactionTest {

    @Test
    void cloudTokensToStringNeverContainsTokenValues() {
        CloudTokens tokens = new CloudTokens("access-secret-value", "refresh-secret-value",
                "id-secret-value", "Bearer", 1234L, "openid");
        String text = tokens.toString();
        assertFalse(text.contains("access-secret-value"));
        assertFalse(text.contains("refresh-secret-value"));
        assertFalse(text.contains("id-secret-value"));
        assertTrue(text.contains("access=***"));
        assertTrue(text.contains("refresh=***"));
        assertTrue(text.contains("id=***"));
    }

    @Test
    void apiLeaseToStringIsRedacted() {
        CloudApiClient.Lease lease = new CloudApiClient.Lease("account-key", "access-secret-value", 42L);
        assertFalse(lease.toString().contains("access-secret-value"));
        assertFalse(lease.toString().contains("account-key"));
        assertTrue(lease.toString().contains("***"));
    }
}
