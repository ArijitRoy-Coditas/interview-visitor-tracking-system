package com.coditas.visitortracker.privacy;

import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.audit.AuditService;
import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.common.Db;
import com.coditas.visitortracker.photo.PhotoService;
import com.coditas.visitortracker.settings.Settings;
import com.coditas.visitortracker.settings.SettingsService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Module 11: purge and erase candidate data. One candidate is purged in two steps, so a crash in between only means the next
 * run finishes the job: (1) delete the photo object (a missing object is fine), then (2) in ONE database transaction blank
 * the personal data, set {@code purged_at}, blank the related e-mails and write the audit entry. The interview row itself
 * stays, so every statistic keeps counting it.
 */
@Service
public class RetentionService {
    private static final Logger log = LoggerFactory.getLogger(RetentionService.class);
    public static final int BATCH = 100;
    /** FR-PR edge case: a candidate overdue by more than this is reported as a problem. */
    public static final Duration OVERDUE_AFTER = Duration.ofDays(2);
    private static final int AUDIT_BATCH = 5000;

    public record Due(UUID candidateId, UUID interviewId, String ref, Instant exitedAt) {}

    /** Result of one run. {@code dueRefs} is only filled for a dry run. */
    public record RunResult(boolean dryRun, String trigger, int retentionDays, Instant cutoff, int candidatesDue, int purged, int failed,
                            boolean stoppedEarly, int auditRows, int orphanPhotos, List<String> dueRefs, long durationMs, Instant ranAt) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final AuditService audit;
    private final PhotoService photos;
    private final OrphanPhotoSweeper sweeper;
    private final SettingsService settings;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final ObjectMapper json;
    private final ReentrantLock running = new ReentrantLock();

    public RetentionService(JdbcClient jdbc, TransactionTemplate tx, AuditService audit, PhotoService photos, OrphanPhotoSweeper sweeper,
                            SettingsService settings, Clock clock, MeterRegistry metrics, ObjectMapper json) {
        this.jdbc = jdbc; this.tx = tx; this.audit = audit; this.photos = photos; this.sweeper = sweeper;
        this.settings = settings; this.clock = clock; this.metrics = metrics; this.json = json;
    }

    /** Candidates whose interview exited before {@code now - retentionDays} (never one that is still inside). */
    public Instant cutoff(int retentionDays) { return clock.instant().minus(Duration.ofDays(retentionDays)); }

    public List<Due> findDue(Instant cutoff, int limit) {
        return jdbc.sql("""
                SELECT c.id AS cid, i.id AS iid, i.public_ref, i.exited_at
                FROM candidates c JOIN interviews i ON i.candidate_id = c.id
                WHERE c.purged_at IS NULL AND i.status = 'EXITED' AND i.exited_at < :cutoff
                ORDER BY i.exited_at, c.id LIMIT :lim
                """).param("cutoff", Db.ts(cutoff)).param("lim", limit)
                .query((rs, n) -> new Due(Db.uuid(rs, "cid"), Db.uuid(rs, "iid"), rs.getString("public_ref"), Db.instant(rs, "exited_at"))).list();
    }

    public long countDue(Instant cutoff) {
        return jdbc.sql("""
                SELECT count(*) FROM candidates c JOIN interviews i ON i.candidate_id = c.id
                WHERE c.purged_at IS NULL AND i.status = 'EXITED' AND i.exited_at < :cutoff
                """).param("cutoff", Db.ts(cutoff)).query(Long.class).single();
    }

    // ---- one candidate ------------------------------------------------------------------------------------------------

    /**
     * Purges one candidate; idempotent. {@code erasureReason == null} means retention, otherwise an erasure on request.
     * @return false when the candidate was already purged (nothing was changed)
     */
    public boolean purgeCandidate(UUID candidateId, Actor actor, String erasureReason) {
        var row = jdbc.sql("""
                SELECT c.photo_key, c.purged_at, i.id AS iid, i.status
                FROM candidates c JOIN interviews i ON i.candidate_id = c.id WHERE c.id = :id
                """).param("id", candidateId).query((rs, n) -> new Object[]{rs.getString("photo_key"), rs.getObject("purged_at"),
                        Db.uuid(rs, "iid"), rs.getString("status")}).optional().orElseThrow(() -> ApiException.notFound("Candidate"));
        if (row[1] != null) return false;
        if (!"EXITED".equals(row[3]))
            throw ApiException.conflict("CANDIDATE_INSIDE", "The candidate is still inside the building. Data can only be erased after the exit.");
        String photoKey = (String) row[0];
        UUID interviewId = (UUID) row[2];

        // Step 1: the photo object. Outside the DB transaction on purpose: if we crash after this, the row still says
        // "not purged" and the next run simply deletes nothing and finishes step 2.
        if (photoKey != null) photos.delete(photoKey);

        // Step 2: one transaction.
        return Boolean.TRUE.equals(tx.execute(st -> {
            Object purgedAt = jdbc.sql("SELECT purged_at FROM candidates WHERE id = :id FOR UPDATE").param("id", candidateId)
                    .query((rs, n) -> rs.getObject("purged_at")).single();
            if (purgedAt != null) return false; // someone else finished it while we were deleting the photo
            // Re-check under the lock: the interview may have been exited-then-... (it cannot re-open, but be explicit).
            jdbc.sql("""
                    UPDATE candidates SET full_name = 'Purged', phone = NULL, email = NULL, id_proof_type = NULL,
                           id_proof_number_enc = NULL, id_proof_last4 = NULL, photo_key = NULL, photo_content_type = NULL,
                           purged_at = :now
                    WHERE id = :id
                    """).param("now", Db.ts(clock.instant())).param("id", candidateId).update();
            int emails = jdbc.sql("""
                    UPDATE email_outbox SET to_address = NULL, cc_addresses = NULL, subject = '(purged)', body_html = NULL, body_text = NULL,
                           last_error = CASE WHEN last_error IS NULL THEN NULL ELSE '(purged)' END, lease_until = NULL,
                           status = CASE WHEN status IN ('PENDING', 'SENDING') THEN 'SUPERSEDED' ELSE status END
                    WHERE interview_id = :iv
                    """).param("iv", interviewId).update();
            jdbc.sql("UPDATE email_attempts SET response_text = NULL WHERE email_id IN (SELECT id FROM email_outbox WHERE interview_id = :iv)")
                    .param("iv", interviewId).update();
            Map<String, Object> d = new LinkedHashMap<>();
            if (erasureReason != null) d.put("reason", erasureReason); else d.put("reason", "retention");
            d.put("photoDeleted", photoKey != null);
            d.put("emailsBlanked", emails);
            audit.record(erasureReason != null ? AuditAction.CANDIDATE_ERASED : AuditAction.DATA_PURGED, actor, "candidate", candidateId,
                    interviewId, d);
            return true;
        }));
    }

    // ---- a run -----------------------------------------------------------------------------------------------------------

    /**
     * Purges everything due. Batches of {@value #BATCH}; stops at the first error and reports it (the next run resumes, because
     * nothing is half-done in the database). A dry run changes nothing and writes no audit entry.
     * @throws ApiException 409 RETENTION_RUNNING when another run is in progress
     */
    public RunResult run(Actor actor, String trigger, boolean dryRun) {
        if (!running.tryLock()) throw ApiException.conflict("RETENTION_RUNNING", "A retention run is already in progress.");
        long t0 = System.nanoTime();
        try {
            Settings s = settings.current();
            Instant cutoff = cutoff(s.retentionDays());
            Instant auditCutoff = clock.instant().minus(Duration.ofDays(s.auditRetentionDays()));
            int due = (int) countDue(cutoff);
            if (dryRun) {
                List<String> refs = findDue(cutoff, 20).stream().map(Due::ref).toList();
                int auditRows = jdbc.sql("SELECT count(*) FROM audit_log WHERE occurred_at < :c").param("c", Db.ts(auditCutoff)).query(Integer.class).single();
                return new RunResult(true, trigger, s.retentionDays(), cutoff, due, 0, 0, false, auditRows, sweeper.findOrphans().size(), refs, ms(t0), clock.instant());
            }
            int purged = 0, failed = 0;
            boolean stopped = false;
            outer:
            while (true) {
                List<Due> batch = findDue(cutoff, BATCH);
                if (batch.isEmpty()) break;
                int progress = 0;
                for (Due d : batch) {
                    try {
                        if (purgeCandidate(d.candidateId(), actor, null)) { purged++; progress++; }
                    } catch (RuntimeException e) {
                        failed++; stopped = true;
                        log.error("Retention purge stopped at candidate {}: {}", d.candidateId(), e.getClass().getSimpleName());
                        break outer;
                    }
                }
                if (progress == 0 || batch.size() < BATCH) break;
            }
            int auditRows = 0, orphans = 0;
            if (!stopped) {
                try { auditRows = purgeAuditLog(auditCutoff); } catch (RuntimeException e) {
                    failed++; stopped = true; log.error("Audit log purge failed: {}", e.getClass().getSimpleName());
                }
            }
            if (!stopped) {
                try { orphans = sweeper.sweep(); } catch (RuntimeException e) {
                    failed++; stopped = true; log.error("Orphan photo sweep failed: {}", e.getClass().getSimpleName());
                }
            }
            RunResult r = new RunResult(false, trigger, s.retentionDays(), cutoff, due, purged, failed, stopped, auditRows, orphans, List.of(), ms(t0), clock.instant());
            audit.record(AuditAction.RETENTION_RUN, actor, "retention", null, null, runDetails(r));
            metrics.counter("retention_candidates_purged").increment(purged);
            if (failed > 0) metrics.counter("retention_run_errors").increment(failed);
            log.info("Retention run ({}): {} due, {} purged, {} failed, {} audit rows, {} orphan photos", trigger, due, purged, failed, auditRows, orphans);
            return r;
        } finally {
            running.unlock();
        }
    }

    private static long ms(long t0) { return (System.nanoTime() - t0) / 1_000_000; }

    static Map<String, Object> runDetails(RunResult r) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("trigger", r.trigger());
        d.put("ranAt", r.ranAt().toString());
        d.put("retentionDays", r.retentionDays());
        d.put("candidatesDue", r.candidatesDue());
        d.put("purged", r.purged());
        d.put("failed", r.failed());
        d.put("stoppedEarly", r.stoppedEarly());
        d.put("auditRowsDeleted", r.auditRows());
        d.put("orphanPhotosDeleted", r.orphanPhotos());
        d.put("durationMs", r.durationMs());
        return d;
    }

    /** Deletes audit rows older than the audit retention; the append-only trigger lets this transaction (and only it) delete. */
    int purgeAuditLog(Instant before) {
        int total = 0;
        while (true) {
            Integer n = tx.execute(st -> {
                jdbc.sql("SELECT set_config('app.audit_purge', 'on', true)").query().listOfRows();
                return jdbc.sql("DELETE FROM audit_log WHERE id IN (SELECT id FROM audit_log WHERE occurred_at < :c ORDER BY id LIMIT :lim)")
                        .param("c", Db.ts(before)).param("lim", AUDIT_BATCH).update();
            });
            total += n == null ? 0 : n;
            if (n == null || n < AUDIT_BATCH) return total;
        }
    }

    // ---- status ------------------------------------------------------------------------------------------------------------

    /** The most recent 02:00 (company zone) that is not after now. */
    public Instant lastBoundary() {
        Settings s = settings.current();
        ZonedDateTime now = clock.instant().atZone(s.companyTimezone());
        ZonedDateTime b = now.toLocalDate().atTime(2, 0).atZone(s.companyTimezone());
        if (b.isAfter(now)) b = b.minusDays(1);
        return b.toInstant();
    }

    public Instant nextBoundary() {
        Settings s = settings.current();
        ZonedDateTime now = clock.instant().atZone(s.companyTimezone());
        ZonedDateTime b = now.toLocalDate().atTime(2, 0).atZone(s.companyTimezone());
        if (!b.isAfter(now)) b = b.plusDays(1).toLocalDate().atTime(2, 0).atZone(s.companyTimezone());
        return b.toInstant();
    }

    /** Has the scheduled run for the most recent 02:00 already happened? (read from the audit log, so it survives restarts) */
    public boolean scheduledRunDone() {
        Integer n = jdbc.sql("""
                SELECT count(*) FROM audit_log WHERE action = 'RETENTION_RUN' AND details->>'trigger' = 'SCHEDULED'
                      AND CAST(details->>'ranAt' AS timestamptz) >= :b
                """).param("b", Db.ts(lastBoundary())).query(Integer.class).single();
        return n != null && n > 0;
    }

    public Map<String, Object> status() {
        Settings s = settings.current();
        Instant cutoff = cutoff(s.retentionDays());
        Instant overdueCutoff = cutoff.minus(OVERDUE_AFTER);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("retentionDays", s.retentionDays());
        m.put("auditRetentionDays", s.auditRetentionDays());
        m.put("timeZone", s.companyTimezone().getId());
        m.put("cutoff", cutoff);
        m.put("nextRunAt", scheduledRunDone() ? nextBoundary() : clock.instant());
        m.put("nextRunPending", !scheduledRunDone());
        m.put("candidatesDue", countDue(cutoff));
        m.put("overdueMoreThan2Days", countDue(overdueCutoff));
        m.put("purgedTotal", jdbc.sql("SELECT count(*) FROM candidates WHERE purged_at IS NOT NULL").query(Long.class).single());
        m.put("auditRowsDue", jdbc.sql("SELECT count(*) FROM audit_log WHERE occurred_at < :c")
                .param("c", Db.ts(clock.instant().minus(Duration.ofDays(s.auditRetentionDays())))).query(Long.class).single());
        m.put("orphanPhotos", sweeper.findOrphans().size());
        m.put("insideNow", jdbc.sql("SELECT count(*) FROM interviews WHERE status <> 'EXITED'").query(Long.class).single());
        var last = jdbc.sql("SELECT occurred_at, actor_label, details::text AS d FROM audit_log WHERE action = 'RETENTION_RUN' ORDER BY id DESC LIMIT 1")
                .query((rs, n) -> {
                    Map<String, Object> l = new LinkedHashMap<>();
                    l.put("at", Db.instant(rs, "occurred_at"));
                    l.put("by", rs.getString("actor_label"));
                    try { l.put("details", json.readTree(rs.getString("d"))); } catch (Exception e) { /* leave out */ }
                    return l;
                }).optional();
        last.ifPresent(l -> m.put("lastRun", l));
        return m;
    }
}
