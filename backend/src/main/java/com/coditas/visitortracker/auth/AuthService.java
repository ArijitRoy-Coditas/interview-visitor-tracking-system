package com.coditas.visitortracker.auth;

import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.audit.AuditService;
import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.common.AppProperties;
import com.coditas.visitortracker.notification.EmailContent;
import com.coditas.visitortracker.notification.OutboxService;
import com.coditas.visitortracker.user.*;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AuthService {
    public static final int MAX_FAILED = 5;
    public static final Duration LOCK_FOR = Duration.ofMinutes(15);

    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final PasswordPolicy policy;
    private final AuditService audit;
    private final UserTokenService tokens;
    private final OutboxService outbox;
    private final AppProperties props;
    private final SessionRevoker sessions;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final String dummyHash;

    public AuthService(UserRepository users, PasswordEncoder encoder, PasswordPolicy policy, AuditService audit,
                       UserTokenService tokens, OutboxService outbox, AppProperties props, SessionRevoker sessions,
                       TransactionTemplate tx, Clock clock) {
        this.users = users; this.encoder = encoder; this.policy = policy; this.audit = audit; this.tokens = tokens;
        this.outbox = outbox; this.props = props; this.sessions = sessions; this.tx = tx; this.clock = clock;
        this.dummyHash = encoder.encode("dummy-password-for-timing");
    }

    private ApiException generic() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "LOGIN_FAILED", "Email or password is wrong.");
    }

    /** Checks credentials, handles lockout, audits. Returns the user on success. */
    public UserRow authenticate(String email, String password) {
        Optional<UserRow> found = users.findByEmail(email == null ? "" : email);
        if (found.isEmpty()) {
            encoder.matches(password == null ? "" : password, dummyHash); // keep timing similar
            tx.executeWithoutResult(s -> audit.record(AuditAction.LOGIN_FAILED, Actor.system("Login"), "user", null, null, Map.of("reason", "unknown_email")));
            throw generic();
        }
        UserRow u = found.get();
        var actor = new Actor("USER", u.id(), u.role().name(), u.name());
        if (!u.active()) {
            encoder.matches(password == null ? "" : password, dummyHash);
            tx.executeWithoutResult(s -> audit.record(AuditAction.LOGIN_FAILED, actor, "user", u.id(), null, Map.of("reason", "inactive")));
            throw generic();
        }
        if (u.lockedAt(clock.instant())) {
            tx.executeWithoutResult(s -> audit.record(AuditAction.LOGIN_FAILED, actor, "user", u.id(), null, Map.of("reason", "locked")));
            throw new ApiException(HttpStatus.LOCKED, "ACCOUNT_LOCKED",
                    "Too many wrong attempts. The account is locked for a while - try later or ask an Admin to unlock it.");
        }
        if (password == null || !encoder.matches(password, u.passwordHash())) {
            int n = users.recordFailure(u.id());
            boolean locked = n >= MAX_FAILED;
            if (locked) users.lock(u.id(), clock.instant().plus(LOCK_FOR));
            tx.executeWithoutResult(s -> {
                audit.record(AuditAction.LOGIN_FAILED, actor, "user", u.id(), null, Map.of("reason", "bad_password", "attempt", n));
                if (locked) audit.record(AuditAction.ACCOUNT_LOCKED, actor, "user", u.id(), null, Map.of("minutes", LOCK_FOR.toMinutes()));
            });
            throw generic();
        }
        users.loginSucceeded(u.id(), clock.instant());
        tx.executeWithoutResult(s -> audit.record(AuditAction.LOGIN_SUCCESS, actor, "user", u.id(), null, null));
        return u;
    }

    public static AuthUser principal(UserRow u) {
        return new AuthUser(u.id(), u.name(), u.email(), u.role(), u.mustChangePassword());
    }

    public void changePassword(UUID userId, String current, String next) {
        UserRow u = users.findById(userId).orElseThrow(() -> ApiException.notFound("User"));
        if (!encoder.matches(current == null ? "" : current, u.passwordHash()))
            throw ApiException.badRequest("WRONG_PASSWORD", "The current password is not correct.");
        policy.check(next, u.email());
        if (encoder.matches(next, u.passwordHash()))
            throw ApiException.badRequest("WEAK_PASSWORD", "The new password must be different from the current one.");
        tx.executeWithoutResult(s -> {
            users.setPassword(userId, encoder.encode(next), false);
            audit.record(AuditAction.PASSWORD_CHANGED, new Actor("USER", u.id(), u.role().name(), u.name()), "user", userId, null, null);
        });
    }

    /** Always succeeds from the caller's point of view (no user enumeration). */
    public void forgotPassword(String email) {
        users.findByEmail(email == null ? "" : email).filter(UserRow::active).ifPresent(u -> tx.executeWithoutResult(s -> {
            String raw = tokens.create(u.id(), "PASSWORD_RESET", Duration.ofHours(1));
            outbox.enqueue("PASSWORD_RESET", "reset:" + u.id() + ":" + raw.substring(0, 8), List.of(u.email()), List.of(), null, null,
                    EmailContent.of("Reset your Interview Visitor Tracker password", "Password reset",
                            List.of("We received a request to reset your password. If it was not you, ignore this email.",
                                    "The link works once and expires in 1 hour."),
                            "Choose a new password", props.baseUrl() + "/set-password/" + raw));
            audit.record(AuditAction.PASSWORD_RESET_REQUESTED, Actor.system("Login"), "user", u.id(), null, null);
        }));
    }

    public void resetPassword(String token, String newPassword) {
        // One transaction: a too-weak password rolls back the "token used" mark, so the user can retry with the same link.
        UUID uid = tx.execute(s -> {
            UUID id = tokens.consume(token);
            UserRow u = users.findById(id).orElseThrow(() -> ApiException.notFound("User"));
            policy.check(newPassword, u.email());
            users.setPassword(id, encoder.encode(newPassword), false);
            audit.record(AuditAction.PASSWORD_RESET_DONE, new Actor("USER", u.id(), u.role().name(), u.name()), "user", id, null, null);
            return id;
        });
        sessions.revokeAll(uid);
    }
}
