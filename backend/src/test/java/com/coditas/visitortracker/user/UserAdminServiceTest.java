package com.coditas.visitortracker.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.auth.AuthService;
import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.support.IntegrationTestBase;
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

class UserAdminServiceTest extends IntegrationTestBase {
    @Autowired UserAdminService service;
    @Autowired AuthService auth;
    @Autowired FindByIndexNameSessionRepository<? extends Session> sessions;

    UserRow admin;
    Actor actor;

    @BeforeEach
    void admin() {
        admin = createUser(Role.ADMIN, "Ada Admin", "ada.min@example.com");
        actor = Actor.user(principal(admin));
    }

    private List<Map<String, Object>> invites() {
        return jdbc.sql("SELECT * FROM email_outbox WHERE type='USER_INVITE' ORDER BY created_at, id").query().listOfRows();
    }

    private static String tokenIn(Map<String, Object> email) {
        Matcher m = Pattern.compile("http://app\\.test/set-password/([A-Za-z0-9_-]+)").matcher((String) email.get("body_text"));
        assertThat(m.find()).as("set-password link in the email").isTrue();
        return m.group(1);
    }

    private ApiException expect(Runnable r) {
        try { r.run(); } catch (ApiException e) { return e; }
        throw new AssertionError("expected ApiException");
    }

    private void addSession(UUID userId) {
        @SuppressWarnings("unchecked")
        FindByIndexNameSessionRepository<Session> repo = (FindByIndexNameSessionRepository<Session>) sessions;
        Session s = repo.createSession();
        s.setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, userId.toString());
        repo.save(s);
    }

    // ---- create + invite ------------------------------------------------------------------------------------------

    @Test
    void createQueuesExactlyOneInviteWithASetPasswordLink() {
        UserRow u = service.create("  Priya Rao ", "Priya.Rao@Example.com", " 98765 ", Role.INTERVIEWER, actor, admin.id());

        assertThat(u.email()).isEqualTo("priya.rao@example.com");
        assertThat(u.name()).isEqualTo("Priya Rao");
        assertThat(u.mustChangePassword()).isTrue();
        assertThat(u.active()).isTrue();
        assertThat(invites()).hasSize(1);
        Map<String, Object> mail = invites().get(0);
        assertThat(mail.get("to_address")).isEqualTo("priya.rao@example.com");
        assertThat(mail.get("status")).isEqualTo("PENDING");
        assertThat((String) mail.get("body_html")).contains("http://app.test/set-password/");
        assertThat(tokenIn(mail)).hasSizeGreaterThanOrEqualTo(40);
        assertThat(auditCount(AuditAction.USER_CREATED)).isEqualTo(1);
        assertThat(auditCount(AuditAction.INVITE_SENT)).isEqualTo(1);
        assertThat(audit(AuditAction.INVITE_SENT).get(0).get("details").toString()).contains("\"resend\": false");
    }

    @Test
    void theInviteLinkSetsThePasswordOnceAndTheUserCanLogIn() {
        UserRow u = service.create("Priya Rao", "priya.rao@example.com", null, Role.INTERVIEWER, actor, admin.id());
        String token = tokenIn(invites().get(0));

        // the invited user cannot log in with anything before choosing a password
        assertThatThrownBy(() -> auth.authenticate(u.email(), "whatever-password-1")).isInstanceOf(ApiException.class);

        auth.resetPassword(token, "My-Own-Secret-Pass-5");
        UserRow loggedIn = auth.authenticate(u.email(), "My-Own-Secret-Pass-5");
        assertThat(loggedIn.mustChangePassword()).isFalse();
        assertThat(expect(() -> auth.resetPassword(token, "Another-Secret-Pass-5")).code()).isEqualTo("TOKEN_INVALID");
    }

    @Test
    void duplicateEmailIsA409EvenWithDifferentCase() {
        service.create("Priya Rao", "priya.rao@example.com", null, Role.INTERVIEWER, actor, admin.id());
        ApiException e = expect(() -> service.create("Other Person", "PRIYA.RAO@EXAMPLE.COM", null, Role.GUARD, actor, admin.id()));
        assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(e.code()).isEqualTo("EMAIL_EXISTS");
        // the failed attempt left nothing behind
        assertThat(count("SELECT count(*) FROM users WHERE lower(email)='priya.rao@example.com'")).isEqualTo(1);
        assertThat(invites()).hasSize(1);
        assertThat(auditCount(AuditAction.USER_CREATED)).isEqualTo(1);
    }

    @Test
    void resendInvalidatesThePreviousTokenSoOnlyTheNewestWorks() {
        UserRow u = service.create("Priya Rao", "priya.rao@example.com", null, Role.INTERVIEWER, actor, admin.id());
        service.sendInvite(u.id(), actor, true);

        List<Map<String, Object>> mails = invites();
        assertThat(mails).hasSize(2);
        String oldToken = tokenIn(mails.get(0)), newToken = tokenIn(mails.get(1));
        assertThat(newToken).isNotEqualTo(oldToken);
        assertThat(audit(AuditAction.INVITE_SENT).get(1).get("details").toString()).contains("\"resend\": true");

        assertThat(expect(() -> auth.resetPassword(oldToken, "My-Own-Secret-Pass-5")).code()).isEqualTo("TOKEN_INVALID");
        auth.resetPassword(newToken, "My-Own-Secret-Pass-5");
        assertThat(auth.authenticate(u.email(), "My-Own-Secret-Pass-5")).isNotNull();
    }

    @Test
    void resendForAnUnknownUserIs404() {
        assertThat(expect(() -> service.sendInvite(UUID.randomUUID(), actor, true)).status()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    // ---- last admin ---------------------------------------------------------------------------------------------

    @Test
    void theLastActiveAdminCannotBeDeactivated() {
        ApiException e = expect(() -> service.deactivate(admin.id(), actor));
        assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(e.code()).isEqualTo("LAST_ADMIN");
        assertThat(users.findById(admin.id()).orElseThrow().active()).isTrue();
        assertThat(auditCount(AuditAction.USER_DEACTIVATED)).isZero();
    }

    @Test
    void theLastActiveAdminCannotBeDemoted() {
        ApiException e = expect(() -> service.update(admin.id(), "Ada Admin", null, Role.GUARD, actor));
        assertThat(e.code()).isEqualTo("LAST_ADMIN");
        assertThat(users.findById(admin.id()).orElseThrow().role()).isEqualTo(Role.ADMIN);
    }

    @Test
    void updatingTheLastAdminWithoutChangingTheRoleIsFine() {
        UserRow u = service.update(admin.id(), "Ada Renamed", "123", Role.ADMIN, actor);
        assertThat(u.name()).isEqualTo("Ada Renamed");
        assertThat(auditCount(AuditAction.USER_UPDATED)).isEqualTo(1);
        assertThat(auditCount(AuditAction.USER_ROLE_CHANGED)).isZero();
    }

    @Test
    void anInactiveAdminDoesNotCountAsAnotherAdmin() {
        UserRow second = createUser(Role.ADMIN, "Second Admin", "second.admin@example.com");
        users.setActive(second.id(), false);
        assertThat(expect(() -> service.deactivate(admin.id(), actor)).code()).isEqualTo("LAST_ADMIN");
        assertThat(expect(() -> service.update(admin.id(), "Ada", null, Role.INTERVIEWER, actor)).code()).isEqualTo("LAST_ADMIN");
    }

    @Test
    void withTwoAdminsOneCanBeDeactivatedOrDemotedButNotTheOtherAfterwards() {
        UserRow second = createUser(Role.ADMIN, "Second Admin", "second.admin@example.com");
        service.deactivate(second.id(), actor);
        assertThat(users.findById(second.id()).orElseThrow().active()).isFalse();
        assertThat(expect(() -> service.deactivate(admin.id(), actor)).code()).isEqualTo("LAST_ADMIN");

        service.activate(second.id(), actor);
        service.update(admin.id(), "Ada Admin", null, Role.GUARD, actor); // an admin may demote themself while another exists
        assertThat(users.findById(admin.id()).orElseThrow().role()).isEqualTo(Role.GUARD);
        assertThat(expect(() -> service.update(second.id(), "Second Admin", null, Role.GUARD, actor)).code()).isEqualTo("LAST_ADMIN");
    }

    // ---- deactivate / role change end sessions ----------------------------------------------------------------------

    @Test
    void deactivatingAUserEndsAllTheirSessionsAndBlocksLogin() {
        UserRow g = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com");
        addSession(g.id());
        addSession(g.id());
        assertThat(sessions.findByPrincipalName(g.id().toString())).hasSize(2);

        service.deactivate(g.id(), actor);

        assertThat(sessions.findByPrincipalName(g.id().toString())).isEmpty();
        assertThat(expect(() -> auth.authenticate(g.email(), PASSWORD)).code()).isEqualTo("LOGIN_FAILED");
        assertThat(auditCount(AuditAction.USER_DEACTIVATED)).isEqualTo(1);

        service.activate(g.id(), actor);
        assertThat(auth.authenticate(g.email(), PASSWORD)).isNotNull();
    }

    @Test
    void changingTheRoleEndsSessionsAndIsAudited() {
        UserRow g = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com");
        addSession(g.id());
        UserRow updated = service.update(g.id(), "Gary Guard", null, Role.INTERVIEWER, actor);
        assertThat(updated.role()).isEqualTo(Role.INTERVIEWER);
        assertThat(sessions.findByPrincipalName(g.id().toString())).isEmpty();
        assertThat(audit(AuditAction.USER_ROLE_CHANGED).get(0).get("details").toString()).contains("GUARD").contains("INTERVIEWER");
    }

    @Test
    void unknownUserIs404ForUpdateDeactivateActivateUnlock() {
        UUID id = UUID.randomUUID();
        assertThat(expect(() -> service.update(id, "x", null, Role.GUARD, actor)).status()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(expect(() -> service.deactivate(id, actor)).status()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(expect(() -> service.activate(id, actor)).status()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(expect(() -> service.unlock(id, actor)).status()).isEqualTo(HttpStatus.NOT_FOUND);
    }
}
