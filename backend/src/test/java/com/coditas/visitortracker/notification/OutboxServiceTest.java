package com.coditas.visitortracker.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.support.IntegrationTestBase;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

class OutboxServiceTest extends IntegrationTestBase {
    @Autowired OutboxService outbox;
    @Autowired TransactionTemplate tx;

    static EmailContent content(String subject) {
        return EmailContent.of(subject, "Heading", List.of("Body line"), "Open", "https://app.test/x");
    }

    @Test
    void enqueueStoresAPendingEmailWithRenderedBodiesAndAudits() {
        boolean queued = outbox.enqueue("USER_INVITE", "k1", List.of("a@x.com", "b@x.com"), List.of("cc@x.com"), null, null, content("Hello"));
        assertThat(queued).isTrue();
        Map<String, Object> row = jdbc.sql("SELECT * FROM email_outbox").query().singleRow();
        assertThat(row).containsEntry("type", "USER_INVITE").containsEntry("status", "PENDING").containsEntry("attempts", 0)
                .containsEntry("to_address", "a@x.com,b@x.com").containsEntry("cc_addresses", "cc@x.com")
                .containsEntry("subject", "Hello").containsEntry("idempotency_key", "k1");
        assertThat((String) row.get("body_html")).contains("<h1").contains("Heading").contains("https://app.test/x");
        assertThat((String) row.get("body_text")).contains("Heading").contains("Body line").contains("https://app.test/x");
        assertThat(row.get("lease_until")).isNull();
        assertThat(audit(AuditAction.EMAIL_QUEUED)).hasSize(1);
        assertThat(audit(AuditAction.EMAIL_QUEUED).get(0)).containsEntry("entity_id", row.get("id").toString());
        assertThat(audit(AuditAction.EMAIL_QUEUED).get(0).get("details").toString()).contains("USER_INVITE");
        verify(outboxWorker).wake();
    }

    @Test
    void withoutCcTheColumnIsNull() {
        outbox.enqueue("USER_INVITE", "k1", List.of("a@x.com"), null, null, null, content("Hello"));
        assertThat(jdbc.sql("SELECT cc_addresses FROM email_outbox").query().singleRow()).containsEntry("cc_addresses", null);
    }

    @Test
    void theSameIdempotencyKeyIsQueuedOnlyOnce() {
        assertThat(outbox.enqueue("OVERTIME_ALERT", "alert:1:initial", List.of("a@x.com"), List.of(), null, null, content("First"))).isTrue();
        assertThat(outbox.enqueue("OVERTIME_ALERT", "alert:1:initial", List.of("a@x.com"), List.of(), null, null, content("Second"))).isFalse();
        assertThat(outbox.enqueue("OVERTIME_ALERT", "alert:1:initial", List.of("other@x.com"), List.of(), null, null, content("Third"))).isFalse();
        assertThat(count("SELECT count(*) FROM email_outbox")).isEqualTo(1);
        assertThat(jdbc.sql("SELECT subject FROM email_outbox").query(String.class).single()).isEqualTo("First");
        assertThat(auditCount(AuditAction.EMAIL_QUEUED)).as("only the real enqueue is audited").isEqualTo(1);
        assertThat(outbox.enqueue("OVERTIME_ALERT", "alert:1:reminder:1", List.of("a@x.com"), List.of(), null, null, content("Other key"))).isTrue();
        assertThat(count("SELECT count(*) FROM email_outbox")).isEqualTo(2);
    }

    @Test
    void noRecipientsIsANoOp() {
        assertThat(outbox.enqueue("X", "k1", List.of(), List.of(), null, null, content("s"))).isFalse();
        assertThat(outbox.enqueue("X", "k2", null, List.of(), null, null, content("s"))).isFalse();
        assertThat(count("SELECT count(*) FROM email_outbox")).isZero();
        assertThat(auditCount(AuditAction.EMAIL_QUEUED)).isZero();
        verify(outboxWorker, never()).wake();
    }

    @Test
    void aRolledBackBusinessTransactionLeavesNoEmailAndNoWakeUp() {
        try {
            tx.executeWithoutResult(s -> {
                outbox.enqueue("USER_INVITE", "rb", List.of("a@x.com"), List.of(), null, null, content("s"));
                throw new IllegalStateException("business failure");
            });
        } catch (IllegalStateException expected) { /* rolled back */ }
        assertThat(count("SELECT count(*) FROM email_outbox")).isZero();
        assertThat(auditCount(AuditAction.EMAIL_QUEUED)).isZero();
        verify(outboxWorker, never()).wake();
        // the key is free again
        assertThat(outbox.enqueue("USER_INVITE", "rb", List.of("a@x.com"), List.of(), null, null, content("s"))).isTrue();
    }

    @Test
    void theWorkerIsWokenOnlyAfterTheCommit() {
        tx.executeWithoutResult(s -> {
            outbox.enqueue("USER_INVITE", "w", List.of("a@x.com"), List.of(), null, null, content("s"));
            verify(outboxWorker, never()).wake(); // still inside the transaction
        });
        verify(outboxWorker).wake();
    }
}
