package com.coditas.visitortracker.notification;

import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.audit.AuditService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Transactional outbox. Business code calls enqueue() inside its own DB transaction: if that transaction
 * commits the email is guaranteed to exist, if it rolls back no email exists. The unique idempotency key
 * makes repeated enqueues harmless.
 */
@Service
public class OutboxService {
    private final JdbcClient jdbc;
    private final EmailTemplateService templates;
    private final AuditService audit;
    private final OutboxWorker worker;

    public OutboxService(JdbcClient jdbc, EmailTemplateService templates, AuditService audit, @Lazy OutboxWorker worker) {
        this.jdbc = jdbc; this.templates = templates; this.audit = audit; this.worker = worker;
    }

    /** @return true if a new email was queued, false if the idempotency key already existed. */
    public boolean enqueue(String type, String idempotencyKey, List<String> to, List<String> cc, UUID interviewId, UUID alertId,
                           EmailContent content) {
        if (to == null || to.isEmpty()) return false;
        UUID id = jdbc.sql("""
                INSERT INTO email_outbox (type, interview_id, alert_id, to_address, cc_addresses, subject, body_html, body_text,
                                          status, idempotency_key)
                VALUES (:type, :iv, :al, :to, :cc, :subject, :html, :text, 'PENDING', :key)
                ON CONFLICT (idempotency_key) DO NOTHING RETURNING id
                """)
                .param("type", type).param("iv", interviewId).param("al", alertId)
                .param("to", String.join(",", to)).param("cc", cc == null || cc.isEmpty() ? null : String.join(",", cc))
                .param("subject", content.subject()).param("html", templates.html(content)).param("text", templates.text(content))
                .param("key", idempotencyKey).query(UUID.class).optional().orElse(null);
        if (id == null) return false;
        audit.record(AuditAction.EMAIL_QUEUED, Actor.system("Mailer"), "email", id, interviewId, Map.of("type", type));
        wakeAfterCommit();
        return true;
    }

    private void wakeAfterCommit() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { worker.wake(); }
            });
        } else {
            worker.wake();
        }
    }
}
