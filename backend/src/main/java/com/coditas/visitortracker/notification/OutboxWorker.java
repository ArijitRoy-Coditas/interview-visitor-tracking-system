package com.coditas.visitortracker.notification;

import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.audit.AuditService;
import com.coditas.visitortracker.common.AppProperties;
import com.coditas.visitortracker.common.Db;
import com.coditas.visitortracker.common.events.EmailFailedEvent;
import com.coditas.visitortracker.settings.SettingsService;
import com.coditas.visitortracker.user.UserRepository;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends queued emails: claim (SKIP LOCKED + 2 minute lease) -> send -> record attempt -> retry/fail.
 * Delivery is at-least-once: a crash between "SMTP accepted" and "mark sent" can produce a duplicate (harmless).
 */
@Component
public class OutboxWorker {
    private static final Logger log = LoggerFactory.getLogger(OutboxWorker.class);

    private record Row(UUID id, String type, UUID interviewId, UUID alertId, String to, String cc, String subject,
                       String html, String text, int attempts) {}

    private final JdbcClient jdbc;
    private final EmailSender sender;
    private final AppProperties props;
    private final TransactionTemplate tx;
    private final AuditService audit;
    private final ApplicationEventPublisher events;
    private final OutboxService outbox;
    private final UserRepository users;
    private final SettingsService settings;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final ExecutorService wakeExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "outbox-wake");
        t.setDaemon(true);
        return t;
    });

    public OutboxWorker(JdbcClient jdbc, EmailSender sender, AppProperties props, TransactionTemplate tx, AuditService audit,
                        ApplicationEventPublisher events, OutboxService outbox, UserRepository users, SettingsService settings, Clock clock) {
        this.jdbc = jdbc; this.sender = sender; this.props = props; this.tx = tx; this.audit = audit; this.events = events;
        this.outbox = outbox; this.users = users; this.settings = settings; this.clock = clock;
    }

    /** Called right after a commit that queued an email, for low latency. */
    public void wake() { wakeExecutor.submit(this::runOnce); }

    @Scheduled(fixedDelayString = "${app.outbox-poll-ms:2000}", initialDelay = 3000)
    public void poll() { runOnce(); }

    public void runOnce() {
        if (!running.compareAndSet(false, true)) return;
        try {
            for (int guard = 0; guard < 20; guard++) {
                List<Row> batch = claim(20);
                if (batch.isEmpty()) break;
                for (Row r : batch) {
                    try { process(r); } catch (Exception e) { log.error("Outbox processing error for {}", r.id(), e); }
                }
            }
        } catch (Exception e) {
            log.error("Outbox worker error", e);
        } finally {
            running.set(false);
        }
    }

    private List<Row> claim(int n) {
        return jdbc.sql("""
                UPDATE email_outbox o SET status = 'SENDING', lease_until = now() + interval '2 minutes', attempts = o.attempts + 1
                WHERE o.id IN (
                   SELECT id FROM email_outbox
                   WHERE (status = 'PENDING' AND next_attempt_at <= now()) OR (status = 'SENDING' AND lease_until < now())
                   ORDER BY next_attempt_at LIMIT :n FOR UPDATE SKIP LOCKED)
                RETURNING o.id, o.type, o.interview_id, o.alert_id, o.to_address, o.cc_addresses, o.subject, o.body_html, o.body_text, o.attempts
                """).param("n", n).query((rs, i) -> new Row(Db.uuid(rs, "id"), rs.getString("type"), Db.uuid(rs, "interview_id"),
                Db.uuid(rs, "alert_id"), rs.getString("to_address"), rs.getString("cc_addresses"), rs.getString("subject"),
                rs.getString("body_html"), rs.getString("body_text"), rs.getInt("attempts"))).list();
    }

    private static List<String> split(String s) { return s == null || s.isBlank() ? List.of() : Arrays.asList(s.split(",")); }

    private void process(Row r) {
        // Several reminders piled up (e.g. SMTP was down)? Only the newest one is worth sending.
        if (r.type().equals("OVERTIME_REMINDER") && r.alertId() != null) {
            boolean newer = jdbc.sql("""
                    SELECT EXISTS (SELECT 1 FROM email_outbox WHERE alert_id = :a AND type = 'OVERTIME_REMINDER' AND id <> :id
                                   AND created_at > (SELECT created_at FROM email_outbox WHERE id = :id)
                                   AND status IN ('PENDING','SENDING','SENT'))
                    """).param("a", r.alertId()).param("id", r.id()).query(Boolean.class).single();
            if (newer) {
                jdbc.sql("UPDATE email_outbox SET status='SUPERSEDED', lease_until=NULL WHERE id=:id").param("id", r.id()).update();
                return;
            }
        }
        long t0 = System.nanoTime();
        SendResult res = sender.send(new OutgoingEmail(props.mail().from(), split(r.to()), split(r.cc()), r.subject(), r.html(), r.text()));
        int ms = (int) ((System.nanoTime() - t0) / 1_000_000);

        jdbc.sql("""
                INSERT INTO email_attempts (email_id, outcome, response_code, response_text, duration_ms)
                VALUES (:id, :o, :c, :t, :ms)
                """).param("id", r.id()).param("o", res.ok() ? "OK" : res.permanent() ? "PERM_FAIL" : "TEMP_FAIL")
                .param("c", res.code()).param("t", res.text()).param("ms", ms).update();

        if (res.ok()) {
            tx.executeWithoutResult(s -> {
                jdbc.sql("UPDATE email_outbox SET status='SENT', sent_at=now(), provider_message_id=:m, lease_until=NULL, last_error=NULL WHERE id=:id")
                        .param("m", res.messageId()).param("id", r.id()).update();
                audit.record(AuditAction.EMAIL_SENT, Actor.system("Mailer"), "email", r.id(), r.interviewId(), Map.of("type", r.type()));
            });
            return;
        }
        Duration delay = res.permanent() ? null : RetryPolicy.nextDelay(r.type(), r.attempts());
        if (delay != null) {
            jdbc.sql("UPDATE email_outbox SET status='PENDING', next_attempt_at=:t, lease_until=NULL, last_error=:e WHERE id=:id")
                    .param("t", Db.ts(clock.instant().plus(delay))).param("e", res.code() + ": " + res.text()).param("id", r.id()).update();
            return;
        }
        markFailed(r, res);
    }

    private void markFailed(Row r, SendResult res) {
        tx.executeWithoutResult(s -> {
            jdbc.sql("UPDATE email_outbox SET status='FAILED', lease_until=NULL, last_error=:e WHERE id=:id")
                    .param("e", res.code() + ": " + res.text()).param("id", r.id()).update();
            audit.record(AuditAction.EMAIL_FAILED, Actor.system("Mailer"), "email", r.id(), r.interviewId(),
                    Map.of("type", r.type(), "error", res.code()));
            // Time-critical email that never arrived: tell the Admins so a human can phone the interviewer.
            if (RetryPolicy.isCritical(r.type()) && !r.type().equals("ALERT_DELIVERY_FALLBACK")) {
                List<String> admins = fallbackRecipients();
                EmailContent c = EmailContent.of("[Delivery failed] " + r.subject(), "An important email could not be delivered",
                        List.of("The email \"" + r.subject() + "\" to " + r.to() + " could not be delivered after several attempts.",
                                "Reason: " + res.text(), "Please contact the interviewer by phone."),
                        "Open dashboard", props.baseUrl() + "/admin");
                outbox.enqueue("ALERT_DELIVERY_FALLBACK", "fallback:" + r.id(), admins, List.of(), r.interviewId(), r.alertId(), c);
            }
        });
        events.publishEvent(new EmailFailedEvent(r.id(), r.interviewId(), r.type()));
    }

    List<String> fallbackRecipients() {
        List<String> esc = settings.current().escalationEmails();
        return new ArrayList<>(esc.isEmpty() ? users.activeAdminEmails() : esc);
    }
}
