package com.coditas.visitortracker.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.common.Hashing;
import com.coditas.visitortracker.support.IntegrationTestBase;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class UserTokenServiceTest extends IntegrationTestBase {
    @Autowired UserTokenService tokens;

    private void assertInvalid(String raw) {
        assertThatThrownBy(() -> tokens.consume(raw)).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.code()).isEqualTo("TOKEN_INVALID");
            assertThat(e.status().value()).isEqualTo(400);
        });
    }

    @Test
    void aTokenCanBeConsumedExactlyOnce() {
        UserRow u = createUser(Role.GUARD, "Tok Guard", "tok.guard@example.com");
        String raw = tokens.create(u.id(), "INVITE", Duration.ofHours(24));
        assertThat(tokens.consume(raw)).isEqualTo(u.id());
        assertInvalid(raw);
    }

    @Test
    void anExpiredTokenIsRejected() {
        UserRow u = createUser(Role.GUARD, "Tok Guard", "tok.guard@example.com");
        assertInvalid(tokens.create(u.id(), "INVITE", Duration.ofMillis(-1)));
        assertThat(count("SELECT count(*) FROM user_tokens WHERE used_at IS NOT NULL")).isZero(); // not even marked used
    }

    @Test
    void unknownNullAndBlankTokensAreRejected() {
        assertInvalid("nope");
        assertInvalid("");
        assertInvalid(null);
    }

    @Test
    void onlyTheSha256HashIsStored() {
        UserRow u = createUser(Role.GUARD, "Tok Guard", "tok.guard@example.com");
        String raw = tokens.create(u.id(), "PASSWORD_RESET", Duration.ofHours(1));
        assertThat(raw).hasSizeGreaterThanOrEqualTo(40).matches("[A-Za-z0-9_-]+");
        Map<String, Object> row = jdbc.sql("SELECT * FROM user_tokens").query().singleRow();
        assertThat(row.get("token_hash")).isEqualTo(Hashing.sha256Hex(raw));
        assertThat(row.values().stream().map(String::valueOf)).noneMatch(v -> v.contains(raw));
    }

    @Test
    void creatingANewTokenInvalidatesTheOlderUnusedOnes() {
        UserRow u = createUser(Role.GUARD, "Tok Guard", "tok.guard@example.com");
        UserRow other = createUser(Role.GUARD, "Other Guard", "other.guard@example.com");
        String first = tokens.create(u.id(), "INVITE", Duration.ofHours(24));
        String otherToken = tokens.create(other.id(), "INVITE", Duration.ofHours(24));
        String second = tokens.create(u.id(), "INVITE", Duration.ofHours(24));
        assertInvalid(first);
        assertThat(tokens.consume(second)).isEqualTo(u.id());
        assertThat(tokens.consume(otherToken)).isEqualTo(other.id()); // other users are untouched
    }

    @Test
    void whenTwoRequestsRaceForTheSameTokenExactlyOneWins() throws Exception {
        UserRow u = createUser(Role.GUARD, "Tok Guard", "tok.guard@example.com");
        String raw = tokens.create(u.id(), "INVITE", Duration.ofHours(24));
        int n = 8;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<UUID>> results = new java.util.ArrayList<>();
            for (int i = 0; i < n; i++) {
                Callable<UUID> c = () -> { go.await(); try { return tokens.consume(raw); } catch (ApiException e) { return null; } };
                results.add(pool.submit(c));
            }
            go.countDown();
            int wins = 0;
            for (Future<UUID> f : results) if (f.get() != null) wins++;
            assertThat(wins).isEqualTo(1);
        } finally { pool.shutdownNow(); }
    }
}
