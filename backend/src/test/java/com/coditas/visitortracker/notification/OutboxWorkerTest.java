package com.coditas.visitortracker.notification;

import static org.assertj.core.api.Assertions.assertThat;

import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.common.AppProperties;
import com.coditas.visitortracker.interview.Interview;
import com.coditas.visitortracker.settings.SettingsService;
import com.coditas.visitortracker.support.IntegrationTestBase;
import com.coditas.visitortracker.timer.handler.DeadlineHandler;
import com.coditas.visitortracker.user.Role;
import com.coditas.visitortracker.user.UserRepository;
import com.coditas.visitortracker.user.UserRow;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.support.TransactionTemplate;

/** The outbox worker against the real database with a scripted fake SMTP sender. */
class OutboxWorkerTest extends IntegrationTestBase {
    @Autowired OutboxService outbox;
    @Autowired AppProperties props;
    @Autowired TransactionTemplate tx;
    @Autowired com.coditas.visitortracker.audit.AuditService auditService;
    @Autowired ApplicationContext ctx;
    @Autowired UserRepository userRepo;
    @Autowired SettingsService settings;
    @Autowired Clock realClock;
    @Autowired DeadlineHandler deadlines;

    private UUID enqueue(String type, String key, String to) {
        assertThat(outbox.enqueue(type, key, List.of(to), List.of(), null, null, OutboxServiceTest.content("Subject " + key))).isTrue();
        return emailId(key);
    }

    private UUID emailId(String key) {
        return jdbc.sql("SELECT id FROM email_outbox WHERE idempotency_key=:k").param("k", key).query(UUID.class).single();
    }

    private Map<String, Object> row(UUID id) { return jdbc.sql("SELECT * FROM email_outbox WHERE id=:i").param("i", id).query().singleRow(); }

    private List<Map<String, Object>> attempts(UUID id) {
        return jdbc.sql("SELECT * FROM email_attempts WHERE email_id=:i ORDER BY id").param("i", id).query().listOfRows();
    }

    private void makeDueNow(UUID id) {
        jdbc.sql("UPDATE email_outbox SET next_attempt_at = now() - interval '1 second' WHERE id=:i").param("i", id).update();
    }

    private Instant ts(Object o) { return ((Timestamp) o).toInstant(); }

    // ---- success ---------------------------------------------------------------------------------------------------

    @Test
    void aSuccessfulSendMarksTheEmailSentWithAnAttemptRowAndAnAuditEntry() {
        UUID id = enqueue("USER_INVITE", "ok", "dest@x.com");
        outboxWorker.runOnce();

        Map<String, Object> r = row(id);
        assertThat(r).containsEntry("status", "SENT").containsEntry("attempts", 1).containsEntry("last_error", null).containsEntry("lease_until", null);
        assertThat(r.get("sent_at")).isNotNull();
        assertThat(r.get("provider_message_id").toString()).startsWith("fake-");
        assertThat(attempts(id)).hasSize(1);
        assertThat(attempts(id).get(0)).containsEntry("outcome", "OK").containsEntry("response_code", "OK");
        assertThat(attempts(id).get(0).get("duration_ms")).isNotNull();
        assertThat(audit(AuditAction.EMAIL_SENT)).hasSize(1);
        assertThat(audit(AuditAction.EMAIL_SENT).get(0)).containsEntry("entity_id", id.toString());

        assertThat(mail.delivered()).hasSize(1);
        OutgoingEmail sent = mail.delivered().get(0);
        assertThat(sent.from()).isEqualTo(props.mail().from());
        assertThat(sent.to()).containsExactly("dest@x.com");
        assertThat(sent.subject()).isEqualTo("Subject ok");
        assertThat(sent.html()).contains("<h1").contains("Heading");
        assertThat(sent.text()).contains("Body line");

        outboxWorker.runOnce();
        assertThat(mail.attempts()).as("a sent email is never sent again").hasSize(1);
    }

    @Test
    void ccAndMultipleRecipientsAreSplitBackIntoLists() {
        outbox.enqueue("ESCALATION", "esc", List.of("a@x.com", "b@x.com"), List.of("c@x.com", "d@x.com"), null, null, OutboxServiceTest.content("s"));
        outboxWorker.runOnce();
        assertThat(mail.delivered().get(0).to()).containsExactly("a@x.com", "b@x.com");
        assertThat(mail.delivered().get(0).cc()).containsExactly("c@x.com", "d@x.com");
    }

    @Test
    void manyEmailsAreAllSentInOneRun() {
        for (int i = 0; i < 45; i++) enqueue("USER_INVITE", "bulk" + i, "u" + i + "@x.com");
        outboxWorker.runOnce();
        assertThat(count("SELECT count(*) FROM email_outbox WHERE status='SENT'")).isEqualTo(45);
        assertThat(mail.delivered()).hasSize(45);
    }

    // ---- temporary failures / retry -------------------------------------------------------------------------------

    @Test
    void aTemporaryFailureGoesBackToPendingWithTheNextAttemptFromThePolicy() {
        UUID normal = enqueue("USER_INVITE", "n", "n@x.com");
        UUID critical = enqueue("OVERTIME_ALERT", "c", "c@x.com");
        mail.failTemporarily();
        outboxWorker.runOnce();
        Instant after = clock.instant();

        Map<String, Object> n = row(normal), c = row(critical);
        assertThat(n).containsEntry("status", "PENDING").containsEntry("attempts", 1).containsEntry("lease_until", null).containsEntry("sent_at", null);
        assertThat(n.get("last_error")).isEqualTo("421: service not available");
        assertThat(ts(n.get("next_attempt_at"))).isBetween(after.plus(Duration.ofMinutes(1)).minusSeconds(5), after.plus(Duration.ofMinutes(1)).plusSeconds(1));
        assertThat(c).containsEntry("status", "PENDING").containsEntry("attempts", 1);
        assertThat(ts(c.get("next_attempt_at"))).isBetween(after.plusSeconds(5).minusSeconds(5), after.plusSeconds(6));
        assertThat(attempts(normal)).hasSize(1);
        assertThat(attempts(normal).get(0)).containsEntry("outcome", "TEMP_FAIL").containsEntry("response_code", "421").containsEntry("response_text", "service not available");
        assertThat(auditCount(AuditAction.EMAIL_FAILED)).isZero();

        mail.attempts().clear();
        outboxWorker.runOnce(); // not due yet
        assertThat(mail.attempts()).isEmpty();
    }

    @Test
    void aCriticalEmailIsRetriedOnTheFastScheduleThenFailsAfterSixAttemptsWithAFallbackToTheAdmins() {
        UserRow admin = createUser(Role.ADMIN, "Ada Admin", "ada.min@example.com");
        UUID id = enqueue("OVERTIME_REMINDER", "slow", "interviewer@x.com");
        mail.failTemporarily();
        long[] expectedSeconds = {5, 15, 30, 60, 120};
        for (int attempt = 1; attempt <= 5; attempt++) {
            makeDueNow(id);
            outboxWorker.runOnce();
            Map<String, Object> r = row(id);
            assertThat(r).as("attempt " + attempt).containsEntry("status", "PENDING").containsEntry("attempts", attempt);
            assertThat(Duration.between(clock.instant(), ts(r.get("next_attempt_at"))).getSeconds()).isBetween(expectedSeconds[attempt - 1] - 2, expectedSeconds[attempt - 1]);
        }
        makeDueNow(id);
        outboxWorker.runOnce(); // 6th attempt: give up
        Map<String, Object> r = row(id);
        assertThat(r).containsEntry("status", "FAILED").containsEntry("attempts", 6);
        assertThat(attempts(id)).hasSize(6).allSatisfy(a -> assertThat(a.get("outcome")).isEqualTo("TEMP_FAIL"));
        assertThat(auditCount(AuditAction.EMAIL_FAILED)).isEqualTo(1);
        assertThat(events.emailFailures()).hasSize(1);
        assertThat(events.emailFailures().get(0).emailId()).isEqualTo(id);
        assertThat(events.emailFailures().get(0).emailType()).isEqualTo("OVERTIME_REMINDER");

        List<Map<String, Object>> fallback = jdbc.sql("SELECT * FROM email_outbox WHERE type='ALERT_DELIVERY_FALLBACK'").query().listOfRows();
        assertThat(fallback).hasSize(1);
        assertThat(fallback.get(0)).containsEntry("to_address", admin.email()).containsEntry("idempotency_key", "fallback:" + id).containsEntry("status", "PENDING");
        assertThat(fallback.get(0).get("subject").toString()).startsWith("[Delivery failed]");
        assertThat(fallback.get(0).get("body_text").toString()).contains("interviewer@x.com").contains("phone");
    }

    @Test
    void aNormalEmailRetriesOnTheSlowScheduleUpTo240Minutes() {
        UUID id = enqueue("PASSWORD_RESET", "pw", "u@x.com");
        mail.failTemporarily();
        long[] expectedMinutes = {1, 5, 15, 60, 240};
        for (int attempt = 1; attempt <= 5; attempt++) {
            makeDueNow(id);
            outboxWorker.runOnce();
            Duration d = Duration.between(clock.instant(), ts(row(id).get("next_attempt_at")));
            assertThat(d.toSeconds()).isBetween(expectedMinutes[attempt - 1] * 60 - 3, expectedMinutes[attempt - 1] * 60);
        }
        makeDueNow(id);
        outboxWorker.runOnce();
        assertThat(row(id)).containsEntry("status", "FAILED").containsEntry("attempts", 6);
        assertThat(count("SELECT count(*) FROM email_outbox WHERE type='ALERT_DELIVERY_FALLBACK'")).as("not critical: no fallback").isZero();
        assertThat(events.emailFailures()).hasSize(1);
    }

    @Test
    void anEmailThatRecoversAfterATemporaryFailureIsSentOnTheRetry() {
        UUID id = enqueue("OVERTIME_ALERT", "recover", "i@x.com");
        mail.failTemporarily();
        outboxWorker.runOnce();
        mail.reset();
        makeDueNow(id);
        outboxWorker.runOnce();
        assertThat(row(id)).containsEntry("status", "SENT").containsEntry("attempts", 2).containsEntry("last_error", null);
        assertThat(attempts(id).stream().map(a -> a.get("outcome"))).containsExactly("TEMP_FAIL", "OK");
        assertThat(events.emailFailures()).isEmpty();
    }

    // ---- permanent failures --------------------------------------------------------------------------------------

    @Test
    void aPermanentFailureFailsImmediatelyAndTellsTheAdminsForCriticalTypes() {
        UserRow admin1 = createUser(Role.ADMIN, "Ada Admin", "ada.min@example.com");
        UserRow admin2 = createUser(Role.ADMIN, "Bob Boss", "bob.boss@example.com");
        UserRow inactiveAdmin = createUser(Role.ADMIN, "Old Admin", "old.admin@example.com");
        users.setActive(inactiveAdmin.id(), false);
        UUID id = enqueue("OVERTIME_ALERT", "perm", "gone@x.com");
        mail.failPermanently();
        outboxWorker.runOnce();

        assertThat(row(id)).containsEntry("status", "FAILED").containsEntry("attempts", 1);
        assertThat(row(id).get("last_error")).isEqualTo("550: mailbox unavailable");
        assertThat(attempts(id)).hasSize(1);
        assertThat(attempts(id).get(0)).containsEntry("outcome", "PERM_FAIL");
        // (the always-failing fake sender also fails the fallback in the same run: that second failure is expected here)
        assertThat(events.emailFailures().stream().filter(e -> e.emailType().equals("OVERTIME_ALERT"))).hasSize(1)
                .allSatisfy(e -> assertThat(e.emailId()).isEqualTo(id));
        List<Map<String, Object>> failed = audit(AuditAction.EMAIL_FAILED);
        assertThat(failed).hasSize(2);
        assertThat(failed.get(0).get("details").toString()).contains("OVERTIME_ALERT").contains("550");

        Map<String, Object> fb = jdbc.sql("SELECT * FROM email_outbox WHERE type='ALERT_DELIVERY_FALLBACK'").query().singleRow();
        assertThat(fb.get("to_address").toString().split(",")).containsExactlyInAnyOrder(admin1.email(), admin2.email());
        assertThat(fb.get("body_text").toString()).contains("gone@x.com").contains("mailbox unavailable");
    }

    @Test
    void theFallbackGoesToTheEscalationEmailsWhenConfigured() {
        createUser(Role.ADMIN, "Ada Admin", "ada.min@example.com");
        putSetting("escalation_emails", "hr@x.com, boss@x.com");
        UUID id = enqueue("ESCALATION", "esc", "gone@x.com");
        mail.failPermanently();
        outboxWorker.runOnce();
        assertThat(jdbc.sql("SELECT to_address FROM email_outbox WHERE type='ALERT_DELIVERY_FALLBACK'").query(String.class).single()).isEqualTo("hr@x.com,boss@x.com");
        assertThat(row(id)).containsEntry("status", "FAILED");
    }

    @Test
    void nonCriticalTypesGetNoFallbackEvenOnPermanentFailure() {
        createUser(Role.ADMIN, "Ada Admin", "ada.min@example.com");
        UUID id = enqueue("USER_INVITE", "inv", "gone@x.com");
        mail.failPermanently();
        outboxWorker.runOnce();
        assertThat(row(id)).containsEntry("status", "FAILED");
        assertThat(count("SELECT count(*) FROM email_outbox")).isEqualTo(1);
        assertThat(events.emailFailures()).hasSize(1);
    }

    @Test
    void aFailingFallbackDoesNotCreateAnotherFallback() {
        createUser(Role.ADMIN, "Ada Admin", "ada.min@example.com");
        UUID id = enqueue("OVERTIME_ALERT", "loop", "gone@x.com");
        mail.failPermanently();
        outboxWorker.runOnce(); // the original fails, a fallback is queued and (same run) fails too
        outboxWorker.runOnce();
        assertThat(row(id)).containsEntry("status", "FAILED");
        assertThat(jdbc.sql("SELECT status FROM email_outbox WHERE type='ALERT_DELIVERY_FALLBACK'").query(String.class).single()).isEqualTo("FAILED");
        assertThat(count("SELECT count(*) FROM email_outbox")).as("original + exactly one fallback").isEqualTo(2);
        assertThat(events.emailFailures()).hasSize(2);
    }

    @Test
    void noAdminsAndNoEscalationAddressMeansNoFallbackButNoCrashEither() {
        UUID id = enqueue("OVERTIME_ALERT", "lonely", "gone@x.com");
        mail.failPermanently();
        outboxWorker.runOnce();
        assertThat(row(id)).containsEntry("status", "FAILED");
        assertThat(count("SELECT count(*) FROM email_outbox")).isEqualTo(1);
    }

    // ---- claiming / leases --------------------------------------------------------------------------------------

    @Test
    void aWorkerThatCrashedMidSendHasItsExpiredLeaseReclaimed() {
        UUID id = enqueue("OVERTIME_ALERT", "crash", "i@x.com");
        jdbc.sql("UPDATE email_outbox SET status='SENDING', attempts=1, lease_until = now() - interval '5 seconds' WHERE id=:i").param("i", id).update();
        outboxWorker.runOnce();
        assertThat(row(id)).containsEntry("status", "SENT").containsEntry("attempts", 2);
        assertThat(mail.delivered()).hasSize(1);
    }

    @Test
    void anEmailThatIsStillLeasedOrNotDueIsLeftAlone() {
        UUID leased = enqueue("OVERTIME_ALERT", "leased", "a@x.com");
        UUID future = enqueue("OVERTIME_ALERT", "future", "b@x.com");
        UUID done = enqueue("OVERTIME_ALERT", "done", "c@x.com");
        jdbc.sql("UPDATE email_outbox SET status='SENDING', lease_until = now() + interval '1 minute' WHERE id=:i").param("i", leased).update();
        jdbc.sql("UPDATE email_outbox SET next_attempt_at = now() + interval '1 hour' WHERE id=:i").param("i", future).update();
        jdbc.sql("UPDATE email_outbox SET status='FAILED' WHERE id=:i").param("i", done).update();
        outboxWorker.runOnce();
        assertThat(mail.attempts()).isEmpty();
        assertThat(row(leased)).containsEntry("status", "SENDING");
        assertThat(row(future)).containsEntry("status", "PENDING").containsEntry("attempts", 0);
        assertThat(row(done)).containsEntry("status", "FAILED");
    }

    @Test
    void twoWorkersRunningAtTheSameTimeNeverSendTheSameEmailTwice() throws Exception {
        int emails = 60;
        for (int i = 0; i < emails; i++) enqueue("USER_INVITE", "race" + i, "u" + i + "@x.com");
        mail.behave(e -> { try { Thread.sleep(15); } catch (InterruptedException ignored) { } return com.coditas.visitortracker.notification.SendResult.ok("m-" + e.to()); });
        OutboxWorker a = newWorker(), b = newWorker(), c = newWorker();
        ExecutorService pool = Executors.newFixedThreadPool(3);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<?>> fs = new ArrayList<>();
            for (OutboxWorker w : List.of(a, b, c)) fs.add(pool.submit(() -> { go.await(); w.runOnce(); return null; }));
            go.countDown();
            for (Future<?> f : fs) f.get();
        } finally { pool.shutdownNow(); }

        assertThat(mail.attempts()).hasSize(emails);
        assertThat(mail.attempts().stream().map(e -> e.to().get(0)).distinct().count()).as("each address mailed exactly once").isEqualTo(emails);
        assertThat(count("SELECT count(*) FROM email_outbox WHERE status='SENT' AND attempts=1")).isEqualTo(emails);
        assertThat(count("SELECT count(*) FROM email_attempts")).isEqualTo(emails);
    }

    private OutboxWorker newWorker() {
        return new OutboxWorker(jdbc, mail, props, tx, auditService, ctx, outbox, userRepo, settings, realClock);
    }

    @Test
    void aSecondRunOnTheSameWorkerInstanceWhileOneIsRunningIsSkipped() throws Exception {
        for (int i = 0; i < 5; i++) enqueue("USER_INVITE", "skip" + i, "u" + i + "@x.com");
        CountDownLatch inSend = new CountDownLatch(1), release = new CountDownLatch(1);
        mail.behave(e -> { inSend.countDown(); try { release.await(); } catch (InterruptedException ignored) { } return com.coditas.visitortracker.notification.SendResult.ok("m"); });
        OutboxWorker w = newWorker();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> first = pool.submit(w::runOnce);
            assertThat(inSend.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            w.runOnce(); // returns at once: another run is in progress
            assertThat(mail.attempts()).hasSize(1);
            release.countDown();
            first.get();
        } finally { pool.shutdownNow(); }
        assertThat(mail.delivered()).hasSize(5);
    }

    // ---- superseded reminders --------------------------------------------------------------------------------------

    @Test
    void anOlderOvertimeReminderIsSupersededWhenANewerOneExists() {
        UserRow guard = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com");
        UserRow interviewer = createUser(Role.INTERVIEWER, "Ivy Interviewer", "ivy.iv@example.com");
        Interview iv = checkIn(guard, interviewer, createRoom("Room 1A"), 60);
        clock.freezeAt(iv.deadlineAt().plusSeconds(1));
        deadlines.onDeadline(iv.id(), 0); // opens the alert (+ queues the first OVERTIME_ALERT email)
        UUID alertId = jdbc.sql("SELECT id FROM overtime_alerts").query(UUID.class).single();
        jdbc.sql("UPDATE email_outbox SET status='SENT' WHERE type='OVERTIME_ALERT'").update();

        for (int n = 1; n <= 3; n++)
            outbox.enqueue("OVERTIME_REMINDER", "alert:" + alertId + ":reminder:" + n, List.of("ivy.iv@example.com"), List.of(), iv.id(), alertId, OutboxServiceTest.content("Reminder " + n));
        jdbc.sql("UPDATE email_outbox SET created_at = now() - (interval '1 minute' * (10 - substring(idempotency_key from '[0-9]+$')::int)) WHERE type='OVERTIME_REMINDER'").update();

        outboxWorker.runOnce();

        assertThat(jdbc.sql("SELECT status FROM email_outbox WHERE idempotency_key LIKE '%reminder:1'").query(String.class).single()).isEqualTo("SUPERSEDED");
        assertThat(jdbc.sql("SELECT status FROM email_outbox WHERE idempotency_key LIKE '%reminder:2'").query(String.class).single()).isEqualTo("SUPERSEDED");
        assertThat(jdbc.sql("SELECT status FROM email_outbox WHERE idempotency_key LIKE '%reminder:3'").query(String.class).single()).isEqualTo("SENT");
        assertThat(mail.delivered().stream().map(OutgoingEmail::subject)).containsExactly("Reminder 3");
        assertThat(count("SELECT count(*) FROM email_attempts e JOIN email_outbox o ON o.id=e.email_id WHERE o.status='SUPERSEDED'")).as("superseded ones are never attempted").isZero();
    }

    @Test
    void remindersOfDifferentAlertsDoNotSupersedeEachOther() {
        UserRow guard = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com");
        UserRow interviewer = createUser(Role.INTERVIEWER, "Ivy Interviewer", "ivy.iv@example.com");
        Interview one = checkIn(guard, interviewer, createRoom("Room 1A"), 60), two = checkIn(guard, interviewer, createRoom("Room 1B"), 60);
        clock.freezeAt(one.deadlineAt().plusSeconds(1));
        deadlines.onDeadline(one.id(), 0);
        deadlines.onDeadline(two.id(), 0);
        jdbc.sql("UPDATE email_outbox SET status='SENT' WHERE type='OVERTIME_ALERT'").update();
        for (UUID alert : jdbc.sql("SELECT id FROM overtime_alerts").query(UUID.class).list())
            outbox.enqueue("OVERTIME_REMINDER", "alert:" + alert + ":reminder:1", List.of("ivy.iv@example.com"), List.of(), null, alert, OutboxServiceTest.content("R " + alert));
        outboxWorker.runOnce();
        assertThat(mail.delivered()).hasSize(2);
        assertThat(count("SELECT count(*) FROM email_outbox WHERE status='SUPERSEDED'")).isZero();
    }
}
