package com.coditas.visitortracker.notification;

import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.audit.AuditService;
import com.coditas.visitortracker.auth.AuthUser;
import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.common.Db;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** Module 06: the email log for Admin (search, detail with every attempt, resend, stats). */
@RestController
@RequestMapping("/api/admin/emails")
@PreAuthorize("hasRole('ADMIN')")
public class EmailAdminController {
    private final JdbcClient jdbc;
    private final AuditService audit;
    private final OutboxWorker worker;

    public EmailAdminController(JdbcClient jdbc, AuditService audit, OutboxWorker worker) {
        this.jdbc = jdbc; this.audit = audit; this.worker = worker;
    }

    @GetMapping
    public Map<String, Object> search(@RequestParam(required = false) String status, @RequestParam(required = false) String type,
                                      @RequestParam(required = false) UUID interviewId, @RequestParam(required = false) String q,
                                      @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        StringBuilder w = new StringBuilder(" WHERE 1=1");
        Map<String, Object> p = new LinkedHashMap<>();
        if (status != null && !status.isBlank()) { w.append(" AND e.status = :status"); p.put("status", status); }
        if (type != null && !type.isBlank()) { w.append(" AND e.type = :type"); p.put("type", type); }
        if (interviewId != null) { w.append(" AND e.interview_id = :iv"); p.put("iv", interviewId); }
        if (q != null && !q.isBlank()) { w.append(" AND (e.to_address ILIKE :q OR e.subject ILIKE :q)"); p.put("q", "%" + q.trim() + "%"); }
        int sz = Math.min(Math.max(size, 1), 200);
        long total = jdbc.sql("SELECT count(*) FROM email_outbox e" + w).params(p).query(Long.class).single();
        List<Map<String, Object>> items = jdbc.sql("""
                SELECT e.id, e.type, e.status, e.to_address, e.subject, e.attempts, e.created_at, e.sent_at, e.last_error,
                       e.interview_id, i.public_ref
                FROM email_outbox e LEFT JOIN interviews i ON i.id = e.interview_id
                """ + w + " ORDER BY e.created_at DESC LIMIT :lim OFFSET :off")
                .params(p).param("lim", sz).param("off", (long) Math.max(page, 0) * sz)
                .query((rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", Db.uuid(rs, "id"));
                    m.put("type", rs.getString("type"));
                    m.put("status", rs.getString("status"));
                    m.put("to", rs.getString("to_address"));
                    m.put("subject", rs.getString("subject"));
                    m.put("attempts", rs.getInt("attempts"));
                    m.put("createdAt", Db.instant(rs, "created_at"));
                    m.put("sentAt", Db.instant(rs, "sent_at"));
                    m.put("lastError", rs.getString("last_error"));
                    m.put("interviewId", Db.uuid(rs, "interview_id"));
                    m.put("interviewRef", rs.getString("public_ref"));
                    return m;
                }).list();
        return Map.of("items", items, "total", total, "page", page, "size", sz);
    }

    @GetMapping("/{id}")
    public Map<String, Object> detail(@PathVariable UUID id) {
        Map<String, Object> m = jdbc.sql("""
                SELECT e.*, i.public_ref FROM email_outbox e LEFT JOIN interviews i ON i.id = e.interview_id WHERE e.id = :id
                """).param("id", id).query((rs, n) -> {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("id", Db.uuid(rs, "id"));
            x.put("type", rs.getString("type"));
            x.put("status", rs.getString("status"));
            x.put("to", rs.getString("to_address"));
            x.put("cc", rs.getString("cc_addresses"));
            x.put("subject", rs.getString("subject"));
            x.put("bodyText", rs.getString("body_text"));
            x.put("attempts", rs.getInt("attempts"));
            x.put("createdAt", Db.instant(rs, "created_at"));
            x.put("sentAt", Db.instant(rs, "sent_at"));
            x.put("lastError", rs.getString("last_error"));
            x.put("providerMessageId", rs.getString("provider_message_id"));
            x.put("interviewId", Db.uuid(rs, "interview_id"));
            x.put("interviewRef", rs.getString("public_ref"));
            return x;
        }).optional().orElseThrow(() -> ApiException.notFound("Email"));
        m.put("attemptLog", jdbc.sql("SELECT attempted_at, outcome, response_code, response_text, duration_ms FROM email_attempts WHERE email_id=:id ORDER BY id")
                .param("id", id).query((rs, n) -> Map.<String, Object>of("at", Db.instant(rs, "attempted_at"), "outcome", rs.getString("outcome"),
                        "code", rs.getString("response_code") == null ? "" : rs.getString("response_code"),
                        "text", rs.getString("response_text") == null ? "" : rs.getString("response_text"),
                        "ms", rs.getInt("duration_ms"))).list());
        return m;
    }

    @PostMapping("/{id}/resend")
    @Transactional
    public Map<String, Object> resend(@PathVariable UUID id, @AuthenticationPrincipal AuthUser admin) {
        // Module 11: the retention job / an erasure blanks recipients and bodies; there is nothing left to send.
        Boolean blank = jdbc.sql("SELECT body_html IS NULL AND body_text IS NULL FROM email_outbox WHERE id = :id").param("id", id)
                .query(Boolean.class).optional().orElseThrow(() -> ApiException.notFound("Email"));
        if (Boolean.TRUE.equals(blank))
            throw ApiException.conflict("EMAIL_PURGED", "This email's content was removed by the privacy retention rules and cannot be re-sent.");
        UUID copy = jdbc.sql("""
                INSERT INTO email_outbox (type, interview_id, alert_id, to_address, cc_addresses, subject, body_html, body_text, status,
                                          idempotency_key, related_email_id)
                SELECT type, interview_id, alert_id, to_address, cc_addresses, subject, body_html, body_text, 'PENDING',
                       'resend:' || gen_random_uuid()::text, id
                FROM email_outbox WHERE id = :id RETURNING id
                """).param("id", id).query(UUID.class).optional().orElseThrow(() -> ApiException.notFound("Email"));
        UUID iv = jdbc.sql("SELECT interview_id FROM email_outbox WHERE id=:id").param("id", id).query(UUID.class).optional().orElse(null);
        audit.record(AuditAction.EMAIL_RESENT, Actor.user(admin), "email", copy, iv, Map.of("original", id.toString()));
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override public void afterCommit() { worker.wake(); }
                });
        return Map.of("id", copy);
    }

    @GetMapping("/stats")
    public Map<String, Object> stats() {
        Map<String, Object> m = new LinkedHashMap<>();
        jdbc.sql("SELECT status, count(*) AS c FROM email_outbox WHERE created_at > now() - interval '7 days' GROUP BY status")
                .query((rs, n) -> { m.put(rs.getString("status"), rs.getLong("c")); return null; }).list();
        for (String s : List.of("PENDING", "SENDING", "SENT", "FAILED", "SUPERSEDED")) m.putIfAbsent(s, 0L);
        return m;
    }
}
