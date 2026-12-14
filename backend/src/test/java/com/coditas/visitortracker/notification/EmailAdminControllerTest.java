package com.coditas.visitortracker.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.interview.Interview;
import com.coditas.visitortracker.support.IntegrationTestBase;
import com.coditas.visitortracker.user.Role;
import com.coditas.visitortracker.user.UserRow;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

class EmailAdminControllerTest extends IntegrationTestBase {
    @Autowired MockMvc mvc;
    @Autowired OutboxService outbox;
    UserRow admin, guard, interviewer;
    Interview iv;

    @BeforeEach
    void setUp() {
        admin = createUser(Role.ADMIN, "Ada Admin", "ada.min@example.com");
        guard = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com");
        interviewer = createUser(Role.INTERVIEWER, "Ivy Interviewer", "ivy.iv@example.com");
        iv = checkIn(guard, interviewer, createRoom("Room 1A"), 60);
    }

    private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, UserRow u) { return b.with(authentication(authToken(u))).with(csrf()); }

    private UUID queue(String type, String key, String to, String subject, UUID interviewId) {
        outbox.enqueue(type, key, List.of(to), List.of(), interviewId, null, EmailContent.of(subject, "H", List.of("body"), null, null));
        return jdbc.sql("SELECT id FROM email_outbox WHERE idempotency_key=:k").param("k", key).query(UUID.class).single();
    }

    @Test
    void searchFiltersByStatusTypeInterviewAndFreeText() throws Exception {
        UUID a = queue("OVERTIME_ALERT", "a", "ivy.iv@example.com", "Overtime: Asha Verma", iv.id());
        UUID b = queue("USER_INVITE", "b", "new.hire@example.com", "You are invited", null);
        UUID c = queue("PASSWORD_RESET", "c", "gary.guard@example.com", "Reset your password", null);
        jdbc.sql("UPDATE email_outbox SET status='FAILED', last_error='550: no such user' WHERE id=:i").param("i", b).update();
        jdbc.sql("UPDATE email_outbox SET status='SENT' WHERE id=:i").param("i", c).update();

        mvc.perform(as(get("/api/admin/emails"), admin)).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.items.length()").value(3));
        mvc.perform(as(get("/api/admin/emails").param("status", "FAILED"), admin)).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(b.toString())).andExpect(jsonPath("$.items[0].lastError").value("550: no such user"));
        mvc.perform(as(get("/api/admin/emails").param("type", "OVERTIME_ALERT"), admin)).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(a.toString())).andExpect(jsonPath("$.items[0].interviewRef").value(iv.publicRef()))
                .andExpect(jsonPath("$.items[0].interviewId").value(iv.id().toString()));
        mvc.perform(as(get("/api/admin/emails").param("interviewId", iv.id().toString()), admin)).andExpect(jsonPath("$.total").value(1));
        mvc.perform(as(get("/api/admin/emails").param("q", "NEW.HIRE"), admin)).andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].id").value(b.toString()));
        mvc.perform(as(get("/api/admin/emails").param("q", "your reset"), admin)).andExpect(jsonPath("$.total").value(0)); // substring, not word search
        mvc.perform(as(get("/api/admin/emails").param("q", "reset YOUR"), admin)).andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].id").value(c.toString()));
        mvc.perform(as(get("/api/admin/emails").param("status", "SENT").param("type", "USER_INVITE"), admin)).andExpect(jsonPath("$.total").value(0));
        mvc.perform(as(get("/api/admin/emails").param("status", " ").param("q", " "), admin)).andExpect(jsonPath("$.total").value(3)); // blank filters are ignored
    }

    @Test
    void searchIsNewestFirstAndPagingIsClamped() throws Exception {
        for (int i = 0; i < 5; i++) queue("USER_INVITE", "k" + i, "u" + i + "@x.com", "Mail " + i, null);
        jdbc.sql("UPDATE email_outbox SET created_at = now() - (interval '1 minute' * substring(idempotency_key from '[0-9]+$')::int)").update();
        mvc.perform(as(get("/api/admin/emails").param("size", "2").param("page", "0"), admin)).andExpect(jsonPath("$.items[0].subject").value("Mail 0"))
                .andExpect(jsonPath("$.items[1].subject").value("Mail 1")).andExpect(jsonPath("$.total").value(5)).andExpect(jsonPath("$.size").value(2));
        mvc.perform(as(get("/api/admin/emails").param("size", "2").param("page", "2"), admin)).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].subject").value("Mail 4"));
        mvc.perform(as(get("/api/admin/emails").param("size", "0"), admin)).andExpect(jsonPath("$.size").value(1)).andExpect(jsonPath("$.items.length()").value(1));
        mvc.perform(as(get("/api/admin/emails").param("size", "100000"), admin)).andExpect(jsonPath("$.size").value(200));
        mvc.perform(as(get("/api/admin/emails").param("page", "-3"), admin)).andExpect(status().isOk()).andExpect(jsonPath("$.items[0].subject").value("Mail 0"));
    }

    @Test
    void detailShowsTheBodyAndEveryDeliveryAttempt() throws Exception {
        UUID id = queue("OVERTIME_ALERT", "d", "ivy.iv@example.com", "Overtime", iv.id());
        mail.failTemporarily();
        outboxWorker.runOnce();
        mail.reset();
        jdbc.sql("UPDATE email_outbox SET next_attempt_at = now() - interval '1 second' WHERE id=:i").param("i", id).update();
        outboxWorker.runOnce();

        mvc.perform(as(get("/api/admin/emails/" + id), admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT")).andExpect(jsonPath("$.attempts").value(2))
                .andExpect(jsonPath("$.to").value("ivy.iv@example.com")).andExpect(jsonPath("$.subject").value("Overtime"))
                .andExpect(jsonPath("$.bodyText").value(org.hamcrest.Matchers.containsString("body")))
                .andExpect(jsonPath("$.interviewRef").value(iv.publicRef()))
                .andExpect(jsonPath("$.providerMessageId").value(org.hamcrest.Matchers.startsWith("fake-")))
                .andExpect(jsonPath("$.attemptLog.length()").value(2))
                .andExpect(jsonPath("$.attemptLog[0].outcome").value("TEMP_FAIL")).andExpect(jsonPath("$.attemptLog[0].code").value("421"))
                .andExpect(jsonPath("$.attemptLog[1].outcome").value("OK"));
        mvc.perform(as(get("/api/admin/emails/" + UUID.randomUUID()), admin)).andExpect(status().isNotFound());
    }

    @Test
    void resendCreatesALinkedPendingCopyAndAuditsIt() throws Exception {
        UUID id = queue("OVERTIME_ALERT", "orig", "ivy.iv@example.com", "Overtime", iv.id());
        jdbc.sql("UPDATE email_outbox SET status='FAILED', attempts=6, last_error='boom' WHERE id=:i").param("i", id).update();

        org.mockito.Mockito.clearInvocations(outboxWorker);
        String body = mvc.perform(as(post("/api/admin/emails/" + id + "/resend"), admin)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        UUID copyId = UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));

        assertThat(copyId).isNotEqualTo(id);
        Map<String, Object> copy = jdbc.sql("SELECT * FROM email_outbox WHERE id=:i").param("i", copyId).query().singleRow();
        Map<String, Object> orig = jdbc.sql("SELECT * FROM email_outbox WHERE id=:i").param("i", id).query().singleRow();
        assertThat(copy).containsEntry("status", "PENDING").containsEntry("attempts", 0).containsEntry("related_email_id", id)
                .containsEntry("to_address", "ivy.iv@example.com").containsEntry("subject", "Overtime").containsEntry("type", "OVERTIME_ALERT")
                .containsEntry("interview_id", iv.id()).containsEntry("last_error", null);
        assertThat(copy.get("idempotency_key").toString()).startsWith("resend:").isNotEqualTo(orig.get("idempotency_key"));
        assertThat(copy.get("body_html")).isEqualTo(orig.get("body_html"));
        assertThat(copy.get("body_text")).isEqualTo(orig.get("body_text"));
        assertThat(orig).containsEntry("status", "FAILED").containsEntry("attempts", 6); // the original keeps its history

        assertThat(audit(AuditAction.EMAIL_RESENT)).hasSize(1);
        assertThat(audit(AuditAction.EMAIL_RESENT).get(0)).containsEntry("entity_id", copyId.toString()).containsEntry("actor_user_id", admin.id()).containsEntry("interview_id", iv.id());
        assertThat(audit(AuditAction.EMAIL_RESENT).get(0).get("details").toString()).contains(id.toString());
        verify(outboxWorker).wake();

        outboxWorker.runOnce(); // and it really goes out
        assertThat(mail.delivered()).hasSize(1);
        mvc.perform(as(post("/api/admin/emails/" + UUID.randomUUID() + "/resend"), admin)).andExpect(status().isNotFound());
        assertThat(count("SELECT count(*) FROM email_outbox")).isEqualTo(2);
    }

    @Test
    void resendingTwiceMakesTwoIndependentCopies() throws Exception {
        UUID id = queue("USER_INVITE", "orig", "a@x.com", "Invite", null);
        mvc.perform(as(post("/api/admin/emails/" + id + "/resend"), admin)).andExpect(status().isOk());
        mvc.perform(as(post("/api/admin/emails/" + id + "/resend"), admin)).andExpect(status().isOk());
        assertThat(count("SELECT count(*) FROM email_outbox WHERE related_email_id IS NOT NULL")).isEqualTo(2);
        assertThat(count("SELECT count(DISTINCT idempotency_key) FROM email_outbox")).isEqualTo(3);
    }

    @Test
    void statsCountTheLastSevenDaysByStatusWithZeroesForMissingOnes() throws Exception {
        mvc.perform(as(get("/api/admin/emails/stats"), admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.PENDING").value(0)).andExpect(jsonPath("$.SENDING").value(0)).andExpect(jsonPath("$.SENT").value(0))
                .andExpect(jsonPath("$.FAILED").value(0)).andExpect(jsonPath("$.SUPERSEDED").value(0));
        UUID a = queue("USER_INVITE", "s1", "a@x.com", "s", null), b = queue("USER_INVITE", "s2", "b@x.com", "s", null);
        UUID c = queue("USER_INVITE", "s3", "c@x.com", "s", null), old = queue("USER_INVITE", "s4", "d@x.com", "s", null);
        queue("USER_INVITE", "s5", "e@x.com", "s", null);
        jdbc.sql("UPDATE email_outbox SET status='SENT' WHERE id IN (:a, :b)").param("a", a).param("b", b).update();
        jdbc.sql("UPDATE email_outbox SET status='FAILED' WHERE id=:c").param("c", c).update();
        jdbc.sql("UPDATE email_outbox SET status='SENT', created_at = now() - interval '8 days' WHERE id=:o").param("o", old).update();
        mvc.perform(as(get("/api/admin/emails/stats"), admin)).andExpect(jsonPath("$.SENT").value(2)).andExpect(jsonPath("$.FAILED").value(1))
                .andExpect(jsonPath("$.PENDING").value(1)).andExpect(jsonPath("$.SUPERSEDED").value(0));
    }

    @Test
    void onlyAdminsMayUseTheEmailLog() throws Exception {
        UUID id = queue("USER_INVITE", "x", "a@x.com", "s", null);
        for (UserRow u : new UserRow[]{guard, interviewer}) {
            mvc.perform(as(get("/api/admin/emails"), u)).andExpect(status().isForbidden());
            mvc.perform(as(get("/api/admin/emails/" + id), u)).andExpect(status().isForbidden());
            mvc.perform(as(get("/api/admin/emails/stats"), u)).andExpect(status().isForbidden());
            mvc.perform(as(post("/api/admin/emails/" + id + "/resend"), u)).andExpect(status().isForbidden());
        }
        mvc.perform(get("/api/admin/emails")).andExpect(status().isUnauthorized());
        assertThat(count("SELECT count(*) FROM email_outbox")).isEqualTo(1);
    }
}
