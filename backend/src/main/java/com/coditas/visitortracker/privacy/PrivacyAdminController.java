package com.coditas.visitortracker.privacy;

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
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Module 11 admin tools. This controller is the ONLY place that decrypts an ID number (guarded by a test that scans the
 * sources), and every reveal is audited as ID_NUMBER_VIEWED before the number leaves the server.
 */
@RestController
@PreAuthorize("hasRole('ADMIN')")
public class PrivacyAdminController {
    public record EraseRequest(String reason) {}

    private final JdbcClient jdbc;
    private final RetentionService retention;
    private final FieldEncryptor encryptor;
    private final AuditService audit;

    public PrivacyAdminController(JdbcClient jdbc, RetentionService retention, FieldEncryptor encryptor, AuditService audit) {
        this.jdbc = jdbc; this.retention = retention; this.encryptor = encryptor; this.audit = audit;
    }

    @GetMapping("/api/admin/privacy/retention-status")
    public ResponseEntity<Map<String, Object>> status() {
        return noStore(retention.status());
    }

    /** {@code dryRun=true} only reports what a run would do. */
    @PostMapping("/api/admin/privacy/retention-run")
    public ResponseEntity<RetentionService.RunResult> run(@RequestParam(defaultValue = "false") boolean dryRun,
                                                          @AuthenticationPrincipal AuthUser admin) {
        return noStore(retention.run(Actor.user(admin), "MANUAL", dryRun));
    }

    @PostMapping("/api/admin/candidates/{id}/erase")
    public ResponseEntity<Map<String, Object>> erase(@PathVariable UUID id, @RequestBody(required = false) EraseRequest body,
                                                     @AuthenticationPrincipal AuthUser admin) {
        String reason = body == null || body.reason() == null ? "" : body.reason().trim();
        if (reason.length() < 3) throw ApiException.badRequest("REASON_REQUIRED", "A reason of at least 3 characters is required.");
        if (reason.length() > 500) throw ApiException.badRequest("REASON_TOO_LONG", "The reason must be 500 characters or shorter.");
        boolean done = retention.purgeCandidate(id, Actor.user(admin), reason);
        if (!done) throw ApiException.conflict("ALREADY_PURGED", "This candidate's data has already been erased.");
        return noStore(Map.of("candidateId", id, "erased", true));
    }

    @GetMapping("/api/admin/candidates/{id}/id-number")
    @Transactional
    public ResponseEntity<Map<String, Object>> idNumber(@PathVariable UUID id, @AuthenticationPrincipal AuthUser admin) {
        var row = jdbc.sql("""
                SELECT c.id_proof_type, c.id_proof_number_enc, c.purged_at, i.id AS iid
                FROM candidates c JOIN interviews i ON i.candidate_id = c.id WHERE c.id = :id
                """).param("id", id).query((rs, n) -> new Object[]{rs.getString("id_proof_type"), rs.getBytes("id_proof_number_enc"),
                        rs.getObject("purged_at"), Db.uuid(rs, "iid")}).optional().orElseThrow(() -> ApiException.notFound("Candidate"));
        byte[] enc = (byte[]) row[1];
        if (row[2] != null || enc == null) throw ApiException.notFound("ID number");
        String number = encryptor.decrypt(enc);
        // audited in the same transaction, BEFORE the number is returned; the number itself is never written to the log
        audit.record(AuditAction.ID_NUMBER_VIEWED, Actor.user(admin), "candidate", id, (UUID) row[3],
                Map.of("idProofType", row[0] == null ? "" : row[0]));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("idProofType", row[0]);
        out.put("idNumber", number);
        return noStore(out);
    }

    /** Finds candidates for an erasure request: by name, interview reference, position, phone or email. At most 25. */
    @GetMapping("/api/admin/privacy/candidates")
    public ResponseEntity<Map<String, Object>> search(@RequestParam String q) {
        String term = q == null ? "" : q.trim();
        if (term.length() < 2) throw ApiException.badRequest("QUERY_TOO_SHORT", "Type at least 2 characters.");
        String like = "%" + term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        List<Map<String, Object>> items = jdbc.sql("""
                SELECT c.id AS cid, i.id AS iid, i.public_ref, c.full_name, i.position, i.status, i.exited_at, c.purged_at,
                       c.id_proof_type, c.id_proof_last4, (c.id_proof_number_enc IS NOT NULL) AS has_id
                FROM candidates c JOIN interviews i ON i.candidate_id = c.id
                WHERE c.full_name ILIKE :q ESCAPE '\\' OR i.public_ref ILIKE :q ESCAPE '\\' OR i.position ILIKE :q ESCAPE '\\'
                      OR c.phone ILIKE :q ESCAPE '\\' OR c.email ILIKE :q ESCAPE '\\'
                ORDER BY i.checked_in_at DESC LIMIT 25
                """).param("q", like).query((rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            boolean purged = rs.getObject("purged_at") != null;
            m.put("candidateId", Db.uuid(rs, "cid"));
            m.put("interviewId", Db.uuid(rs, "iid"));
            m.put("ref", rs.getString("public_ref"));
            m.put("name", purged ? "Purged" : rs.getString("full_name"));
            m.put("position", rs.getString("position"));
            m.put("status", rs.getString("status"));
            m.put("exitedAt", Db.instant(rs, "exited_at"));
            m.put("purged", purged);
            m.put("canErase", !purged && "EXITED".equals(rs.getString("status")));
            m.put("idProofType", rs.getString("id_proof_type"));
            m.put("idProofLast4", rs.getString("id_proof_last4"));
            m.put("hasIdNumber", rs.getBoolean("has_id"));
            return m;
        }).list();
        return noStore(Map.of("items", items));
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
