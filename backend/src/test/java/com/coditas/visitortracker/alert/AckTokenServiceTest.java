package com.coditas.visitortracker.alert;

import static org.junit.jupiter.api.Assertions.*;

import com.coditas.visitortracker.common.AppProperties;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AckTokenServiceTest {
    static AckTokenService with(String secret) {
        return new AckTokenService(new AppProperties("http://x", 1, 1000, 1000, 1000, ".", "k", secret, null, null));
    }

    @Test void sameAlertSameToken() {
        UUID id = UUID.randomUUID();
        assertEquals(with("s").tokenFor(id), with("s").tokenFor(id));
    }

    @Test void differentAlertsDifferentTokens() {
        var t = with("s");
        assertNotEquals(t.tokenFor(UUID.randomUUID()), t.tokenFor(UUID.randomUUID()));
    }

    @Test void differentSecretDifferentToken() {
        UUID id = UUID.randomUUID();
        assertNotEquals(with("a").tokenFor(id), with("b").tokenFor(id));
    }

    @Test void tokenIsUrlSafeAndLongEnough() {
        String t = with("s").tokenFor(UUID.randomUUID());
        assertTrue(t.matches("[A-Za-z0-9_-]{43}"), t); // 32 bytes, base64url, no padding
    }

    @Test void onlyTheHashIsStoredAndItDiffersFromTheToken() {
        var s = with("s");
        String t = s.tokenFor(UUID.randomUUID());
        assertNotEquals(t, s.hash(t));
        assertEquals(64, s.hash(t).length());
        assertEquals(s.hash(t), s.hash(t));
    }
}
