package com.coditas.visitortracker.privacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.photo.ObjectStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.test.util.ReflectionTestUtils;

class RetentionServiceTest extends PrivacyTestBase {
    @Autowired RetentionJob job;
    @Autowired OrphanPhotoSweeper sweeper;
    static final Duration D91 = Duration.ofDays(91);

    private RetentionService.RunResult run() { return retention.run(Actor.system("Retention job"), "SCHEDULED", false); }

    private Map<String, Object> candidate(UUID id) { return jdbc.sql("SELECT * FROM candidates WHERE id = :id").param("id", id).query().singleRow(); }

    // ---- criterion 1: what a purge does --------------------------------------------------------------------------------

    @Test
    void purgeRemovesPhotoAndBlanksEveryPersonalColumnButKeepsTheInterview() {
        Seeded s = seed("Asha Verma", D91);
        assertThat(photoExists(s.photoKey())).isTrue();

        RetentionService.RunResult r = run();

        assertThat(r.purged()).isEqualTo(1);
        assertThat(photoExists(s.photoKey())).as("photo object deleted").isFalse();
        Map<String, Object> c = candidate(s.candidateId());
        assertThat(c.get("full_name")).isEqualTo("Purged");
        assertThat(c.get("phone")).isNull();
        assertThat(c.get("email")).isNull();
        assertThat(c.get("id_proof_type")).isNull();
        assertThat(c.get("id_proof_number_enc")).isNull();
        assertThat(c.get("id_proof_last4")).isNull();
        assertThat(c.get("photo_key")).isNull();
        assertThat(c.get("photo_content_type")).isNull();
        assertThat(c.get("purged_at")).isNotNull();
        assertThat(count("SELECT count(*) FROM interviews WHERE id = '" + s.interviewId() + "' AND status = 'EXITED'")).isEqualTo(1);
    }

    @Test
    void theInterviewStillCountsInReportsAfterThePurge() throws Exception {
        Seeded s = seed("Asha Verma", D91);
        String from = clock.instant().minus(Duration.ofDays(95)).toString().substring(0, 10), to = clock.instant().toString().substring(0, 10);
        String before = mvc.perform(as(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/admin/reports/summary")
                .param("from", from).param("to", to), admin)).andReturn().getResponse().getContentAsString();
        run();
        String after = mvc.perform(as(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/admin/reports/summary")
                .param("from", from).param("to", to), admin)).andReturn().getResponse().getContentAsString();
        assertThat(after).isEqualTo(before);
        assertThat(after).contains("\"interviews\":1").contains("\"exited\":1");
        assertThat(s.interviewId()).isNotNull();
    }

    @Test
    void relatedEmailsAreBlankedAndPendingOnesCancelledButUnrelatedMailIsLeftAlone() {
        Seeded s = seed("Asha Verma", D91);
        Seeded other = seed("Other Person", Duration.ofDays(5));
        UUID sent = email(s.interviewId(), "SENT", "ivy.iv@example.com", "Asha Verma is over time");
        UUID failed = email(s.interviewId(), "FAILED", "ivy.iv@example.com", "Asha Verma is over time");
        UUID pending = email(s.interviewId(), "PENDING", "ivy.iv@example.com", "Asha Verma is over time");
        UUID otherMail = email(other.interviewId(), "SENT", "ivy.iv@example.com", "Other Person is over time");
        UUID invite = jdbc.sql("""
                INSERT INTO email_outbox (type, to_address, subject, body_html, body_text, status, idempotency_key)
                VALUES ('USER_INVITE', 'new.hire@example.com', 'You are invited', '<p>hi</p>', 'hi', 'SENT', 'invite:x') RETURNING id
                """).query(UUID.class).single();
        jdbc.sql("INSERT INTO email_attempts (email_id, outcome, response_code, response_text) VALUES (:e, 'PERM_FAIL', '550', '550 ivy.iv@example.com no such user')")
                .param("e", failed).update();

        run();

        for (UUID id : List.of(sent, failed, pending)) {
            Map<String, Object> m = jdbc.sql("SELECT * FROM email_outbox WHERE id = :id").param("id", id).query().singleRow();
            assertThat(m.get("to_address")).isNull();
            assertThat(m.get("cc_addresses")).isNull();
            assertThat(m.get("body_html")).isNull();
            assertThat(m.get("body_text")).isNull();
            assertThat(m.get("subject")).isEqualTo("(purged)");
            assertThat(String.valueOf(m.get("last_error"))).doesNotContain("@");
        }
        assertThat(jdbc.sql("SELECT status FROM email_outbox WHERE id=:i").param("i", pending).query(String.class).single()).isEqualTo("SUPERSEDED");
        assertThat(jdbc.sql("SELECT status FROM email_outbox WHERE id=:i").param("i", failed).query(String.class).single()).as("history kept").isEqualTo("FAILED");
        assertThat(jdbc.sql("SELECT response_text FROM email_attempts").query(String.class).optional()).isEmpty();
        // somebody else's mail and a staff invite are none of the purge's business
        assertThat(jdbc.sql("SELECT body_text FROM email_outbox WHERE id=:i").param("i", otherMail).query(String.class).single()).contains("Other Person");
        assertThat(jdbc.sql("SELECT to_address FROM email_outbox WHERE id=:i").param("i", invite).query(String.class).single()).isEqualTo("new.hire@example.com");
    }

    // ---- the retention cut-off --------------------------------------------------------------------------------------------

    @Test
    void cutoffIsExactlyRetentionDaysAfterTheExit() {
        Seeded justInside = seed("Inside Window", Duration.ofDays(90).minusSeconds(60));
        Seeded justOutside = seed("Outside Window", Duration.ofDays(90).plusSeconds(60));
        run();
        assertThat(candidate(justInside.candidateId()).get("purged_at")).isNull();
        assertThat(candidate(justInside.candidateId()).get("full_name")).isEqualTo("Inside Window");
        assertThat(candidate(justOutside.candidateId()).get("purged_at")).isNotNull();
    }

    @Test
    void shorteningTheRetentionMakesMoreCandidatesDueAndLengtheningNeverBringsDataBack() {
        Seeded forty = seed("Forty Days", Duration.ofDays(40));
        Seeded hundred = seed("Hundred Days", Duration.ofDays(100));
        run();
        assertThat(candidate(forty.candidateId()).get("purged_at")).isNull();
        assertThat(candidate(hundred.candidateId()).get("purged_at")).isNotNull();

        putSetting("retention_days", "30");
        RetentionService.RunResult r = run();
        assertThat(r.purged()).isEqualTo(1);
        assertThat(candidate(forty.candidateId()).get("purged_at")).isNotNull();

        putSetting("retention_days", "365");
        assertThat(run().purged()).isZero();
        assertThat(candidate(hundred.candidateId()).get("full_name")).isEqualTo("Purged");
    }

    @Test
    void aCandidateWhoIsStillInsideIsNeverPurgedHoweverOldTheCheckInIs() {
        Seeded s = seed("Still Here", null);
        jdbc.sql("UPDATE interviews SET checked_in_at = now() - interval '400 days', deadline_at = now() - interval '399 days' WHERE id = :i").param("i", s.interviewId()).update();
        RetentionService.RunResult r = run();
        assertThat(r.candidatesDue()).isZero();
        assertThat(candidate(s.candidateId()).get("purged_at")).isNull();
        assertThat(photoExists(s.photoKey())).isTrue();
        assertThatThrownBy(() -> retention.purgeCandidate(s.candidateId(), Actor.system("x"), "test"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("CANDIDATE_INSIDE"));
    }

    @Test
    void autoClosedAndForcedExitsArePurgedLikeAnyOther() {
        Seeded s = seed("Auto Closed", D91);
        jdbc.sql("UPDATE interviews SET exit_type = 'AUTO_CLOSED' WHERE id = :i").param("i", s.interviewId()).update();
        assertThat(run().purged()).isEqualTo(1);
    }

    // ---- idempotence, crashes, batches -----------------------------------------------------------------------------------------

    @Test
    void aSecondRunDoesNothingAndWritesNoSecondPurgeEntry() {
        seed("Asha Verma", D91);
        assertThat(run().purged()).isEqualTo(1);
        assertThat(run().purged()).isZero();
        assertThat(auditCount(AuditAction.DATA_PURGED)).isEqualTo(1);
        assertThat(auditCount(AuditAction.RETENTION_RUN)).isEqualTo(2);
    }

    @Test
    void purgingTwiceDirectlyReportsNothingChangedTheSecondTime() {
        Seeded s = seed("Asha Verma", D91);
        assertThat(retention.purgeCandidate(s.candidateId(), Actor.system("x"), null)).isTrue();
        assertThat(retention.purgeCandidate(s.candidateId(), Actor.system("x"), null)).isFalse();
        assertThat(auditCount(AuditAction.DATA_PURGED)).isEqualTo(1);
    }

    @Test
    void aCrashBetweenDeletingThePhotoAndTheDatabaseStepIsFinishedByTheNextRun() {
        Seeded s = seed("Asha Verma", D91);
        store.delete(s.photoKey()); // step 1 happened, step 2 did not: the row still looks un-purged
        assertThat(candidate(s.candidateId()).get("purged_at")).isNull();
        RetentionService.RunResult r = run();
        assertThat(r.purged()).isEqualTo(1);
        assertThat(candidate(s.candidateId()).get("full_name")).isEqualTo("Purged");
    }

    @Test
    void anErrorStopsTheRunReportsItAndTheNextRunResumes() throws Exception {
        Seeded first = seed("First", Duration.ofDays(120));
        Seeded broken = seed("Broken", Duration.ofDays(110));
        Seeded last = seed("Last", Duration.ofDays(100));
        // make the photo of the middle candidate undeletable: its key is a non-empty directory
        Path photo = Path.of("target/test-photos").toAbsolutePath().resolve(broken.photoKey());
        Files.delete(photo);
        Files.createDirectories(photo);
        Files.writeString(photo.resolve("x"), "x");
        try {
            RetentionService.RunResult r = run();
            assertThat(r.failed()).isEqualTo(1);
            assertThat(r.stoppedEarly()).isTrue();
            assertThat(r.purged()).isEqualTo(1);
            assertThat(candidate(first.candidateId()).get("purged_at")).isNotNull();
            assertThat(candidate(broken.candidateId()).get("purged_at")).as("failed candidate stays un-purged").isNull();
            assertThat(candidate(last.candidateId()).get("purged_at")).as("run stopped at the error").isNull();
            Map<String, Object> entry = audit(AuditAction.RETENTION_RUN).get(0);
            assertThat(entry.get("details").toString()).contains("\"failed\": 1").contains("\"purged\": 1");
        } finally {
            Files.delete(photo.resolve("x"));
            Files.delete(photo);
        }
        RetentionService.RunResult again = run();
        assertThat(again.failed()).isZero();
        assertThat(again.purged()).isEqualTo(2);
    }

    @Test
    void manyDueCandidatesArePurgedInBatchesOfAHundred() {
        jdbc.sql("""
                WITH c AS (
                  INSERT INTO candidates (full_name, phone, email)
                  SELECT 'Bulk ' || g, '7' || lpad(g::text, 9, '0'), 'bulk' || g || '@mail.test' FROM generate_series(1, 230) g RETURNING id, full_name)
                INSERT INTO interviews (public_ref, client_request_id, candidate_id, position, interviewer_id, room_id, checked_in_by, status,
                       allotted_minutes, max_extensions, deadline_at, checked_in_at, exited_at, exit_type, status_at_exit)
                SELECT 'IV-B-' || row_number() OVER (), gen_random_uuid(), c.id, 'Dev', :iv, :room, :g, 'EXITED', 60, 2,
                       now() - interval '200 days', now() - interval '200 days' - interval '1 hour', now() - interval '200 days', 'NORMAL', 'IN_INTERVIEW' FROM c
                """).param("iv", ivy.id()).param("room", roomA).param("g", guard.id()).update();
        RetentionService.RunResult r = run();
        assertThat(r.candidatesDue()).isEqualTo(230);
        assertThat(r.purged()).isEqualTo(230);
        assertThat(count("SELECT count(*) FROM candidates WHERE purged_at IS NULL")).isZero();
        assertThat(auditCount(AuditAction.DATA_PURGED)).isEqualTo(230);
    }

    @Test
    void aSecondRunWhileOneIsInProgressIsRefused() {
        ReentrantLock lock = (ReentrantLock) ReflectionTestUtils.getField(retention, "running");
        lock.lock();
        try {
            Thread[] t = new Thread[1];
            Throwable[] seen = new Throwable[1];
            t[0] = new Thread(() -> { try { run(); } catch (Throwable e) { seen[0] = e; } });
            t[0].start();
            t[0].join();
            assertThat(seen[0]).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("RETENTION_RUNNING"));
        } catch (InterruptedException e) { throw new AssertionError(e); } finally { lock.unlock(); }
    }

    // ---- dry run -----------------------------------------------------------------------------------------------------------------

    @Test
    void aDryRunChangesNothingWritesNoAuditEntryAndListsReferencesOnly() {
        Seeded s = seed("Asha Verma", D91);
        RetentionService.RunResult r = retention.run(Actor.system("x"), "MANUAL", true);
        assertThat(r.dryRun()).isTrue();
        assertThat(r.candidatesDue()).isEqualTo(1);
        assertThat(r.purged()).isZero();
        assertThat(r.dueRefs()).containsExactly(s.ref());
        assertThat(candidate(s.candidateId()).get("purged_at")).isNull();
        assertThat(photoExists(s.photoKey())).isTrue();
        assertThat(auditCount(AuditAction.RETENTION_RUN)).isZero();
        assertThat(auditCount(AuditAction.DATA_PURGED)).isZero();
    }

    // ---- audit log retention ---------------------------------------------------------------------------------------------------

    private void auditRow(String when, String label) {
        jdbc.sql("INSERT INTO audit_log (occurred_at, actor_type, actor_label, action) VALUES (CAST(:t AS timestamptz), 'SYSTEM', :l, 'LOGIN_SUCCESS')")
                .param("t", when).param("l", label).update();
    }

    @Test
    void auditEntriesOlderThanTheAuditRetentionAreDeletedAndNewerOnesKept() {
        Instant now = clock.instant();
        auditRow(now.minus(Duration.ofDays(400)).toString(), "ancient");
        auditRow(now.minus(Duration.ofDays(366)).toString(), "just too old");
        auditRow(now.minus(Duration.ofDays(364)).toString(), "recent");
        RetentionService.RunResult r = run();
        assertThat(r.auditRows()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT actor_label FROM audit_log WHERE action = 'LOGIN_SUCCESS' ORDER BY id").query(String.class).list()).containsExactly("recent");
        assertThat(audit(AuditAction.RETENTION_RUN).get(0).get("details").toString()).contains("\"auditRowsDeleted\": 2");
    }

    @Test
    void theAuditLogStaysAppendOnlyForEverybodyElse() {
        auditRow(clock.instant().minus(Duration.ofDays(500)).toString(), "ancient");
        run(); // the purge transaction set the flag: it must not leak out of it
        auditRow(clock.instant().minus(Duration.ofDays(500)).toString(), "ancient again");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM audit_log WHERE actor_label = 'ancient again'").update())
                .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("UPDATE audit_log SET actor_label = 'x'").update()).isInstanceOf(DataAccessException.class);
    }

    @Test
    void auditRetentionFollowsTheSetting() {
        putSetting("audit_retention_days", "90");
        auditRow(clock.instant().minus(Duration.ofDays(100)).toString(), "old by setting");
        auditRow(clock.instant().minus(Duration.ofDays(80)).toString(), "fresh by setting");
        assertThat(run().auditRows()).isEqualTo(1);
    }

    // ---- orphan photo sweeper ------------------------------------------------------------------------------------------------------

    private void age(String key, Duration age) throws Exception {
        Path p = Path.of("target/test-photos").toAbsolutePath().resolve(key);
        Files.setLastModifiedTime(p, java.nio.file.attribute.FileTime.from(clock.instant().minus(age)));
    }

    @Test
    void anOrphanPhotoIsDeletedOnlyAfter24HoursAndReferencedOrForeignObjectsAreKept() throws Exception {
        Seeded kept = seed("Has Row", Duration.ofDays(2));
        age(kept.photoKey(), Duration.ofDays(30)); // old but referenced
        store.put("photos/old-orphan.jpg", new byte[]{1, 2, 3});
        store.put("photos/young-orphan.jpg", new byte[]{1, 2, 3});
        store.put("other/not-ours.txt", new byte[]{1});
        age("photos/old-orphan.jpg", Duration.ofHours(25));
        age("photos/young-orphan.jpg", Duration.ofHours(23));
        age("other/not-ours.txt", Duration.ofDays(30));

        assertThat(sweeper.findOrphans()).containsExactly("photos/old-orphan.jpg");
        RetentionService.RunResult r = run();

        assertThat(r.orphanPhotos()).isEqualTo(1);
        assertThat(photoExists("photos/old-orphan.jpg")).isFalse();
        assertThat(photoExists("photos/young-orphan.jpg")).isTrue();
        assertThat(photoExists(kept.photoKey())).isTrue();
        assertThat(photoExists("other/not-ours.txt")).isTrue();
    }

    @Test
    void aStoreThatCannotTellTheAgeOfAnObjectIsNeverSwept() {
        ObjectStore.Entry unknown = new ObjectStore.Entry("photos/x.jpg", null);
        assertThat(unknown.lastModified()).isNull();
        // the interface default (used by a store that does not override listEntries) reports no ages
        ObjectStore noAges = new ObjectStore() {
            public void put(String k, byte[] b) {}
            public java.util.Optional<byte[]> get(String k) { return java.util.Optional.empty(); }
            public void delete(String k) { throw new AssertionError("must not delete"); }
            public List<String> listKeys() { return List.of("photos/x.jpg"); }
        };
        assertThat(new OrphanPhotoSweeper(noAges, jdbc, clock).sweep()).isZero();
    }

    // ---- the nightly job --------------------------------------------------------------------------------------------------------------

    @Test
    void boundariesAre0200InTheCompanyZoneAndFollowTheSetting() {
        clock.freezeAt(Instant.parse("2026-03-10T20:29:00Z")); // 01:59 IST on the 11th
        assertThat(retention.lastBoundary()).isEqualTo(Instant.parse("2026-03-09T20:30:00Z"));
        assertThat(retention.nextBoundary()).isEqualTo(Instant.parse("2026-03-10T20:30:00Z"));
        clock.freezeAt(Instant.parse("2026-03-10T20:30:00Z")); // exactly 02:00 IST
        assertThat(retention.lastBoundary()).isEqualTo(Instant.parse("2026-03-10T20:30:00Z"));
        assertThat(retention.nextBoundary()).isEqualTo(Instant.parse("2026-03-11T20:30:00Z"));
        putSetting("company_timezone", "UTC");
        assertThat(retention.nextBoundary()).isEqualTo(Instant.parse("2026-03-11T02:00:00Z"));
        putSetting("company_timezone", "America/New_York"); // 02:00 does not exist on 8 March 2026 (clocks jump to 03:00)
        clock.freezeAt(Instant.parse("2026-03-08T04:00:00Z"));
        assertThat(retention.nextBoundary()).isEqualTo(Instant.parse("2026-03-08T07:00:00Z")); // 03:00 EDT
    }

    @Test
    void theJobRunsOncePerNightAndCatchesUpAfterDowntime() {
        clock.freezeAt(Instant.parse("2026-03-10T10:00:00Z")); // 15:30 IST: last 02:00 was this morning
        Seeded s = seed("Asha Verma", D91);
        assertThat(retention.scheduledRunDone()).isFalse();
        job.tick(); // the app was "down" at 02:00 and is back now: catches up
        assertThat(candidate(s.candidateId()).get("purged_at")).isNotNull();
        assertThat(auditCount(AuditAction.RETENTION_RUN)).isEqualTo(1);
        assertThat(retention.scheduledRunDone()).isTrue();
        job.tick(); job.tick();
        assertThat(auditCount(AuditAction.RETENTION_RUN)).as("same night: no second run").isEqualTo(1);
        clock.freezeAt(Instant.parse("2026-03-10T20:31:00Z")); // 02:01 IST the next night
        assertThat(retention.scheduledRunDone()).isFalse();
        job.tick();
        assertThat(auditCount(AuditAction.RETENTION_RUN)).isEqualTo(2);
        assertThat(audit(AuditAction.RETENTION_RUN).get(1).get("details").toString()).contains("SCHEDULED");
        assertThat(audit(AuditAction.RETENTION_RUN).get(1).get("actor_label")).isEqualTo("Retention job");
    }

    @Test
    void aManualRunDoesNotCountAsTheScheduledOne() {
        retention.run(Actor.system("admin"), "MANUAL", false);
        assertThat(retention.scheduledRunDone()).isFalse();
    }

    // ---- status ---------------------------------------------------------------------------------------------------------------------------

    @Test
    void statusCountsDueOverdueAndPurgedAndShowsTheLastRun() {
        seed("Due Recently", Duration.ofDays(91));
        seed("Overdue", Duration.ofDays(95));
        seed("Not Due", Duration.ofDays(10));
        Map<String, Object> st = retention.status();
        assertThat(st.get("retentionDays")).isEqualTo(90);
        assertThat(st.get("candidatesDue")).isEqualTo(2L);
        assertThat(st.get("overdueMoreThan2Days")).isEqualTo(1L);
        assertThat(st.get("purgedTotal")).isEqualTo(0L);
        assertThat(st).doesNotContainKey("lastRun");
        run();
        st = retention.status();
        assertThat(st.get("candidatesDue")).isEqualTo(0L);
        assertThat(st.get("purgedTotal")).isEqualTo(2L);
        assertThat(st).containsKey("lastRun");
    }
}
