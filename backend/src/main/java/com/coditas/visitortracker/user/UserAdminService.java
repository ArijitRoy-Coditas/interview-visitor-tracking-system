package com.coditas.visitortracker.user;

import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.audit.AuditService;
import com.coditas.visitortracker.auth.SessionRevoker;
import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.common.AppProperties;
import com.coditas.visitortracker.notification.EmailContent;
import com.coditas.visitortracker.notification.OutboxService;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserAdminService {
    private final UserRepository users;
    private final UserTokenService tokens;
    private final PasswordEncoder encoder;
    private final AuditService audit;
    private final OutboxService outbox;
    private final SessionRevoker sessions;
    private final AppProperties props;

    public UserAdminService(UserRepository users, UserTokenService tokens, PasswordEncoder encoder, AuditService audit,
                            OutboxService outbox, SessionRevoker sessions, AppProperties props) {
        this.users = users; this.tokens = tokens; this.encoder = encoder; this.audit = audit;
        this.outbox = outbox; this.sessions = sessions; this.props = props;
    }

    @Transactional
    public UserRow create(String name, String email, String phone, Role role, Actor actor, UUID actorId) {
        UUID id;
        try {
            // random unusable password; the user sets their own through the invite link
            id = users.insert(name.trim(), email, blankToNull(phone), role, encoder.encode(UUID.randomUUID().toString()), actorId);
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("EMAIL_EXISTS", "A user with that email already exists.");
        }
        audit.record(AuditAction.USER_CREATED, actor, "user", id, null, Map.of("role", role.name()));
        sendInvite(id, actor, false);
        return users.findById(id).orElseThrow();
    }

    @Transactional
    public void sendInvite(UUID userId, Actor actor, boolean resend) {
        UserRow u = users.findById(userId).orElseThrow(() -> ApiException.notFound("User"));
        String raw = tokens.create(userId, "INVITE", Duration.ofHours(24));
        String link = props.baseUrl() + "/set-password/" + raw;
        outbox.enqueue("USER_INVITE", "invite:" + userId + ":" + raw.substring(0, 8), List.of(u.email()), List.of(), null, null,
                EmailContent.of("You have been invited to the Interview Visitor Tracker",
                        "Welcome, " + u.name(),
                        List.of("An account has been created for you with the role " + u.role().name().toLowerCase() + ".",
                                "Use the button below to choose your password. The link works once and expires in 24 hours."),
                        "Set my password", link));
        audit.record(AuditAction.INVITE_SENT, actor, "user", userId, null, Map.of("resend", resend));
    }

    @Transactional
    public UserRow update(UUID id, String name, String phone, Role role, Actor actor) {
        UserRow u = users.findById(id).orElseThrow(() -> ApiException.notFound("User"));
        if (u.role() == Role.ADMIN && role != Role.ADMIN && users.countActiveAdminsExcept(id) == 0)
            throw ApiException.conflict("LAST_ADMIN", "At least one active Admin is required.");
        users.updateProfile(id, name.trim(), blankToNull(phone), role);
        if (role != u.role()) {
            audit.record(AuditAction.USER_ROLE_CHANGED, actor, "user", id, null, Map.of("from", u.role().name(), "to", role.name()));
            sessions.revokeAll(id);
        } else {
            audit.record(AuditAction.USER_UPDATED, actor, "user", id, null, null);
        }
        return users.findById(id).orElseThrow();
    }

    @Transactional
    public void deactivate(UUID id, Actor actor) {
        UserRow u = users.findById(id).orElseThrow(() -> ApiException.notFound("User"));
        if (u.role() == Role.ADMIN && users.countActiveAdminsExcept(id) == 0)
            throw ApiException.conflict("LAST_ADMIN", "The last active Admin cannot be deactivated.");
        users.setActive(id, false);
        sessions.revokeAll(id);
        audit.record(AuditAction.USER_DEACTIVATED, actor, "user", id, null, null);
    }

    @Transactional
    public void activate(UUID id, Actor actor) {
        users.findById(id).orElseThrow(() -> ApiException.notFound("User"));
        users.setActive(id, true);
        audit.record(AuditAction.USER_ACTIVATED, actor, "user", id, null, null);
    }

    @Transactional
    public void unlock(UUID id, Actor actor) {
        users.findById(id).orElseThrow(() -> ApiException.notFound("User"));
        users.unlock(id);
        audit.record(AuditAction.USER_UNLOCKED, actor, "user", id, null, null);
    }

    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}
