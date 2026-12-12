package cloud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.cloud.oidc.Pkce;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PkceTest {

    @Test
    void rfc7636S256Example() {
        // RFC 7636 Appendix B。
        String verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", Pkce.challengeS256(verifier));
    }

    @Test
    void generatedVerifierMatchesLengthAndCharset() {
        for (int i = 0; i < 100; i++) {
            String verifier = Pkce.generateVerifier();
            assertTrue(Pkce.isValidVerifier(verifier));
            assertTrue(verifier.length() >= 43 && verifier.length() <= 128);
            assertTrue(verifier.matches("[A-Za-z0-9\\-._~]+"));
        }
    }

    @Test
    void generatedVerifiersAreUnique() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            assertTrue(seen.add(Pkce.generateVerifier()));
        }
    }

    @Test
    void verifierValidationRejectsBadInput() {
        assertFalse(Pkce.isValidVerifier(null));
        assertFalse(Pkce.isValidVerifier("short"));
        assertFalse(Pkce.isValidVerifier("x".repeat(129)));
        assertFalse(Pkce.isValidVerifier("x".repeat(42) + "!"));
        assertTrue(Pkce.isValidVerifier("x".repeat(43)));
        assertTrue(Pkce.isValidVerifier("x".repeat(128)));
    }

    @Test
    void challengeDiffersForDifferentVerifiers() {
        assertNotEquals(Pkce.challengeS256("a".repeat(43)), Pkce.challengeS256("a".repeat(44)));
    }
}
