package com.coditas.visitortracker.alert;

import com.coditas.visitortracker.common.AppProperties;
import com.coditas.visitortracker.common.Hashing;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * Acknowledge-link tokens. The token is HMAC(secret, alertId): unguessable without the server secret, and every
 * email of the same alert (initial + reminders) can carry the same link without us storing the raw token.
 * Only its SHA-256 hash is stored in the database and looked up.
 */
@Component
public class AckTokenService {
    private final byte[] secret;

    public AckTokenService(AppProperties props) { this.secret = props.ackTokenSecret().getBytes(StandardCharsets.UTF_8); }

    public String tokenFor(UUID alertId) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(("ack:" + alertId).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public String hash(String token) { return Hashing.sha256Hex(token); }
}
