package com.coditas.visitortracker.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.common.Hashing;
import com.coditas.visitortracker.support.IntegrationTestBase;
import com.coditas.visitortracker.user.Role;
import com.coditas.visitortracker.user.UserAdminService;
import com.coditas.visitortracker.user.UserRow;
import com.coditas.visitortracker.user.UserTokenService;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;

/** Lockout, generic errors, password change and reset against the real database (the behaviour IS the SQL counters). */
class AuthServiceTest extends IntegrationTestBase {
    @Autowired AuthService auth;
    @Autowired UserAdminService admin;
    @Autowired UserTokenService tokens;
    @Autowired FindByIndexNameSessionRepository<? extends Session> sessions;

    UserRow guard;

    @BeforeEach
    void user() { guard = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com"); }

    private ApiException failLogin(String email, String password) {
        return (ApiException) catchThrowable(() -> auth.authenticate(email, password));
    }

    private static Throwable catchThrowable(Runnable r) {
        try { r.run(); } catch (Throwable t) { return t; }
        throw new AssertionError("expected an exception");
    }

    private UserRow fresh() { return users.findById(guard.id()).orElseThrow(); }

    // ---- lockout ------------------------------------------------------------------------------------------------

    @Test
    void fifthWrongPasswordLocksTheAccountForFifteenMinutes() {
        for (int i = 1; i <= 4; i++) {
            ApiException e = failLogin(guard.email(), "wrong-password-" + i);
            assertThat(e.status()).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(e.code()).isEqualTo("LOGIN_FAILED");
            assertThat(fresh().failedAttempts()).isEqualTo(i);
            assertThat(fresh().lockedUntil()).isNull();
        }
        ApiException fifth = failLogin(guard.email(), "wrong-password-5");
        // the 5th attempt still answers with the generic message (it must not reveal the lock to a guesser)...
        assertThat(fifth.code()).isEqualTo("LOGIN_FAILED");
        // ...but the account is now locked for 15 minutes
        UserRow u = fresh();
        assertThat(u.lockedUntil()).isNotNull();
        assertThat(Duration.between(clock.instant(), u.lockedUntil()))
                .isBetween(Duration.ofMinutes(15).minusSeconds(5), Duration.ofMinutes(15).plusSeconds(5));
        assertThat(u.failedAttempts()).isZero();
        assertThat(auditCount(AuditAction.LOGIN_FAILED)).isEqualTo(5);
        assertThat(auditCount(AuditAction.ACCOUNT_LOCKED)).isEqualTo(1);
        assertThat(audit(AuditAction.ACCOUNT_LOCKED).get(0)).containsEntry("actor_user_id", guard.id());
    }

    @Test
    void lockedAccountIsRejectedWith423EvenWithTheRightPassword() {
        lockAccount();
        ApiException e = failLogin(guard.email(), PASSWORD);
        assertThat(e.status()).isEqualTo(HttpStatus.LOCKED);
        assertThat(e.code()).isEqualTo("ACCOUNT_LOCKED");
        assertThat(auditCount(AuditAction.LOGIN_SUCCESS)).isZero();
        assertThat(auditCount(AuditAction.LOGIN_FAILED)).isEqualTo(6); // 5 bad passwords + the rejected attempt (reason=locked)
    }

    @Test
    void lockExpiresAfterFifteenMinutes() {
        lockAccount();
        clock.advance(Duration.ofMinutes(14).plusSeconds(55));
        assertThat(failLogin(guard.email(), PASSWORD).code()).isEqualTo("ACCOUNT_LOCKED");
        clock.advance(Duration.ofSeconds(10)); // now 15 min 05 s after the lock
        UserRow u = auth.authenticate(guard.email(), PASSWORD);
        assertThat(u.id()).isEqualTo(guard.id());
        assertThat(fresh().lockedUntil()).isNull();
        assertThat(fresh().failedAttempts()).isZero();
        assertThat(fresh().lastLoginAt()).isNotNull();
    }

    @Test
    void successfulLoginResetsTheFailureCounter() {
        for (int i = 0; i < 4; i++) failLogin(guard.email(), "nope-" + i);
        assertThat(fresh().failedAttempts()).isEqualTo(4);
        auth.authenticate(guard.email(), PASSWORD);
        assertThat(fresh().failedAttempts()).isZero();
        // four more wrong attempts must NOT lock (the earlier four were forgotten)
        for (int i = 0; i < 4; i++) failLogin(guard.email(), "nope-again-" + i);
        assertThat(fresh().lockedUntil()).isNull();
        assertThat(fresh().failedAttempts()).isEqualTo(4);
        assertThat(auditCount(AuditAction.LOGIN_SUCCESS)).isEqualTo(1);
    }

    @Test
    void emailLookupIsCaseInsensitive() {
        assertThat(auth.authenticate("  GARY.Guard@Example.COM ", PASSWORD).id()).isEqualTo(guard.id());
    }

    @Test
    void unknownEmailAndInactiveUserGetTheSameGeneric401AsAWrongPassword() {
        UserRow inactive = createUser(Role.GUARD, "Ina Ctive", "ina.ctive@example.com");
        users.setActive(inactive.id(), false);

        ApiException wrong = failLogin(guard.email(), "wrong-password");
        ApiException unknown = failLogin("nobody@example.com", PASSWORD);
        ApiException off = failLogin(inactive.email(), PASSWORD); // right password, but deactivated

        for (ApiException e : List.of(wrong, unknown, off)) {
            assertThat(e.status()).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(e.code()).isEqualTo("LOGIN_FAILED");
        }
        assertThat(unknown.getMessage()).isEqualTo(wrong.getMessage());
        assertThat(off.getMessage()).isEqualTo(wrong.getMessage());

        // all three are audited with their private reason
        List<Map<String, Object>> rows = audit(AuditAction.LOGIN_FAILED);
        assertThat(rows).hasSize(3);
        assertThat(rows.stream().map(r -> String.valueOf(r.get("details"))).toList())
                .anySatisfy(d -> assertThat(d).contains("bad_password"))
                .anySatisfy(d -> assertThat(d).contains("unknown_email"))
                .anySatisfy(d -> assertThat(d).contains("inactive"));
        // an inactive account does not accumulate failures towards a lock
        assertThat(users.findById(inactive.id()).orElseThrow().failedAttempts()).isZero();
    }

    @Test
    void blankOrNullCredentialsAreJustAGenericFailure() {
        assertThat(failLogin(null, null).code()).isEqualTo("LOGIN_FAILED");
        assertThat(failLogin(guard.email(), null).code()).isEqualTo("LOGIN_FAILED");
        assertThat(fresh().failedAttempts()).isEqualTo(1);
    }

    @Test
    void adminCanUnlockALockedAccount() {
        lockAccount();
        UserRow adminUser = createUser(Role.ADMIN, "Ada Admin", "ada.min@example.com");
        admin.unlock(guard.id(), Actor.user(principal(adminUser)));
        assertThat(fresh().lockedUntil()).isNull();
        assertThat(auth.authenticate(guard.email(), PASSWORD).id()).isEqualTo(guard.id());
        assertThat(auditCount(AuditAction.USER_UNLOCKED)).isEqualTo(1);
    }

    // ---- change password ---------------------------------------------------------------------------------------

    @Test
    void changePasswordRejectsAWrongCurrentPassword() {
        assertThatThrownBy(() -> auth.changePassword(guard.id(), "not-my-password", "Brand-New-Pass-99"))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.code()).isEqualTo("WRONG_PASSWORD");
                });
        assertThat(auditCount(AuditAction.PASSWORD_CHANGED)).isZero();
    }

    @Test
    void changePasswordRejectsWeakAndUnchangedPasswords() {
        assertThatThrownBy(() -> auth.changePassword(guard.id(), PASSWORD, "short"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("WEAK_PASSWORD"));
        assertThatThrownBy(() -> auth.changePassword(guard.id(), PASSWORD, "gary.guard-2026"))   // contains the email name
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("WEAK_PASSWORD"));
        assertThatThrownBy(() -> auth.changePassword(guard.id(), PASSWORD, PASSWORD))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.code()).isEqualTo("WEAK_PASSWORD");
                    assertThat(e.getMessage()).contains("different");
                });
        // nothing changed
        assertThat(auth.authenticate(guard.email(), PASSWORD)).isNotNull();
    }

    @Test
    void changePasswordSucceedsClearsTheMustChangeFlagAndIsAudited() {
        UserRow invited = createUser(Role.INTERVIEWER, "New Hire", "new.hire@example.com", PASSWORD, true);
        auth.changePassword(invited.id(), PASSWORD, "Another-Strong-Pass-1");
        assertThat(users.findById(invited.id()).orElseThrow().mustChangePassword()).isFalse();
        assertThat(auth.authenticate(invited.email(), "Another-Strong-Pass-1")).isNotNull();
        assertThat(failLogin(invited.email(), PASSWORD).code()).isEqualTo("LOGIN_FAILED"); // old password is dead
        assertThat(auditCount(AuditAction.PASSWORD_CHANGED)).isEqualTo(1);
    }

    // ---- forgot / reset ----------------------------------------------------------------------------------------

    @Test
    void forgotPasswordForAnUnknownOrInactiveEmailIsSilent() {
        UserRow inactive = createUser(Role.GUARD, "Off Duty", "off.duty@example.com");
        users.setActive(inactive.id(), false);
        auth.forgotPassword("nobody@example.com");
        auth.forgotPassword(inactive.email());
        auth.forgotPassword(null);
        assertThat(count("SELECT count(*) FROM email_outbox")).isZero();
        assertThat(count("SELECT count(*) FROM user_tokens")).isZero();
        assertThat(auditCount(AuditAction.PASSWORD_RESET_REQUESTED)).isZero();
    }

    @Test
    void forgotPasswordForAKnownEmailQueuesExactlyOneResetEmail() {
        auth.forgotPassword(guard.email());
        assertThat(count("SELECT count(*) FROM email_outbox WHERE type='PASSWORD_RESET'")).isEqualTo(1);
        Map<String, Object> row = jdbc.sql("SELECT * FROM email_outbox").query().singleRow();
        assertThat(row.get("to_address")).isEqualTo(guard.email());
        assertThat(row.get("status")).isEqualTo("PENDING");
        assertThat((String) row.get("body_text")).contains("http://app.test/set-password/");
        assertThat(auditCount(AuditAction.PASSWORD_RESET_REQUESTED)).isEqualTo(1);
        assertThat(auditCount(AuditAction.EMAIL_QUEUED)).isEqualTo(1);
    }

    @Test
    void resetTokenWorksOnceAndTheNewPasswordLogsIn() {
        String token = requestResetToken();
        auth.resetPassword(token, "Reset-To-This-Pass-7");
        assertThat(auth.authenticate(guard.email(), "Reset-To-This-Pass-7").id()).isEqualTo(guard.id());
        assertThat(auditCount(AuditAction.PASSWORD_RESET_DONE)).isEqualTo(1);

        assertThatThrownBy(() -> auth.resetPassword(token, "Second-Use-Pass-88"))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.code()).isEqualTo("TOKEN_INVALID");
                });
        assertThat(failLogin(guard.email(), "Second-Use-Pass-88").code()).isEqualTo("LOGIN_FAILED");
    }

    @Test
    void expiredResetTokenIsRejected() {
        String expired = tokens.create(guard.id(), "PASSWORD_RESET", Duration.ofSeconds(-1));
        assertThatThrownBy(() -> auth.resetPassword(expired, "Reset-To-This-Pass-7"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("TOKEN_INVALID"));
        assertThat(failLogin(guard.email(), "Reset-To-This-Pass-7").code()).isEqualTo("LOGIN_FAILED");
    }

    @Test
    void unknownResetTokenIsRejected() {
        assertThatThrownBy(() -> auth.resetPassword("definitely-not-a-token", "Reset-To-This-Pass-7"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("TOKEN_INVALID"));
    }

    @Test
    void aWeakNewPasswordDoesNotBurnTheOneTimeLink() {
        String token = requestResetToken();
        assertThatThrownBy(() -> auth.resetPassword(token, "short"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("WEAK_PASSWORD"));
        // the user simply tries again with the same link
        auth.resetPassword(token, "Reset-To-This-Pass-7");
        assertThat(auth.authenticate(guard.email(), "Reset-To-This-Pass-7")).isNotNull();
    }

    @Test
    void resetPasswordClearsTheLockAndRevokesEverySession() {
        lockAccount();
        Session s = newSessionFor(guard.id());
        assertThat(sessions.findByPrincipalName(guard.id().toString())).hasSize(1);

        auth.resetPassword(requestResetToken(), "Reset-To-This-Pass-7");

        assertThat(sessions.findByPrincipalName(guard.id().toString())).isEmpty();
        assertThat(sessions.findById(s.getId())).isNull();
        assertThat(fresh().lockedUntil()).isNull();
        assertThat(auth.authenticate(guard.email(), "Reset-To-This-Pass-7")).isNotNull();
    }

    @Test
    void onlyTheSha256HashOfATokenIsStored() {
        String raw = requestResetToken();
        Map<String, Object> row = jdbc.sql("SELECT * FROM user_tokens").query().singleRow();
        assertThat(row.get("token_hash")).isEqualTo(Hashing.sha256Hex(raw)).isNotEqualTo(raw);
        assertThat(row.values().stream().map(String::valueOf)).noneMatch(v -> v.contains(raw));
    }

    // ---- helpers -----------------------------------------------------------------------------------------------

    private void lockAccount() {
        for (int i = 0; i < AuthService.MAX_FAILED; i++) failLogin(guard.email(), "wrong-" + i);
        assertThat(fresh().lockedUntil()).isNotNull();
    }

    private String requestResetToken() {
        auth.forgotPassword(guard.email());
        String text = jdbc.sql("SELECT body_text FROM email_outbox WHERE type='PASSWORD_RESET' ORDER BY created_at DESC LIMIT 1")
                .query(String.class).single();
        Matcher m = Pattern.compile("/set-password/([A-Za-z0-9_-]+)").matcher(text);
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    private Session newSessionFor(UUID userId) {
        @SuppressWarnings("unchecked")
        FindByIndexNameSessionRepository<Session> repo = (FindByIndexNameSessionRepository<Session>) sessions;
        Session s = repo.createSession();
        s.setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, userId.toString());
        repo.save(s);
        return s;
    }
}
