package com.coditas.visitortracker.user;

import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.common.Db;
import com.coditas.visitortracker.common.Hashing;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** One-time tokens for invites and password resets. Only the SHA-256 hash is stored. */
@Service
public class UserTokenService {
    private final JdbcClient jdbc;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public UserTokenService(JdbcClient jdbc, Clock clock) { this.jdbc = jdbc; this.clock = clock; }

    public String create(UUID userId, String type, Duration ttl) {
        byte[] b = new byte[32];
        random.nextBytes(b);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        jdbc.sql("UPDATE user_tokens SET used_at = now() WHERE user_id=:u AND used_at IS NULL").param("u", userId).update();
        jdbc.sql("INSERT INTO user_tokens (user_id, type, token_hash, expires_at) VALUES (:u, :t, :h, :e)")
                .param("u", userId).param("t", type).param("h", Hashing.sha256Hex(raw)).param("e", Db.ts(clock.instant().plus(ttl))).update();
        return raw;
    }

    /** Marks the token used and returns the user id. Throws a friendly error if invalid, used or expired. */
    public UUID consume(String raw) {
        UUID uid = jdbc.sql("""
                UPDATE user_tokens SET used_at = now()
                WHERE token_hash = :h AND used_at IS NULL AND expires_at > now() RETURNING user_id
                """).param("h", Hashing.sha256Hex(raw == null ? "" : raw)).query(UUID.class).optional().orElse(null);
        if (uid == null) throw new ApiException(HttpStatus.BAD_REQUEST, "TOKEN_INVALID", "This link is not valid any more. Please request a new one.");
        return uid;
    }
}
