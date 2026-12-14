package com.coditas.visitortracker.interview;

import static org.assertj.core.api.Assertions.assertThat;

import com.coditas.visitortracker.alert.AlertService;
import com.coditas.visitortracker.alert.OvertimeAlert;
import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.common.events.AlertEvent;
import com.coditas.visitortracker.common.events.InterviewEvent;
import com.coditas.visitortracker.support.IntegrationTestBase;
import com.coditas.visitortracker.timer.handler.DeadlineHandler;
import com.coditas.visitortracker.user.Role;
import com.coditas.visitortracker.user.UserRow;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;

/** The commands against the real database: row locking, audit trail, events after commit, alerts, timestamps. */
class InterviewCommandServiceTest extends IntegrationTestBase {
    @Autowired DeadlineHandler deadlines;
    @Autowired AlertService alerts;

    UserRow guard, interviewer, other, admin;
    UUID room;
    Interview iv;

    @BeforeEach
    void setUp() {
        guard = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com");
        interviewer = createUser(Role.INTERVIEWER, "Ivy Interviewer", "ivy.iv@example.com");
        other = createUser(Role.INTERVIEWER, "Oscar Other", "oscar.other@example.com");
        admin = createUser(Role.ADMIN, "Ada Admin", "ada.min@example.com");
        room = createRoom("Room 1A");
        iv = checkIn(guard, interviewer, room, 60);
        events.clear();
    }

    // ---- helpers ---------------------------------------------------------------------------------------------------

    private Interview reload() { return interviewRepo.find(iv.id()).orElseThrow(); }

    private static ApiException api(Runnable r) {
        try { r.run(); } catch (ApiException e) { return e; }
        throw new AssertionError("expected ApiException");
    }

    /** Moves the clock past the current deadline and fires the deadline handler (what Quartz would do). */
    private void deadlinePasses() {
        Interview cur = reload();
        clock.freezeAt(cur.deadlineAt().plusSeconds(1));
        deadlines.onDeadline(iv.id(), cur.currentCycleNo());
    }

    private OvertimeAlert currentAlert() { return alerts.find(alertId()).orElseThrow(); }

    private UUID alertId() {
        return jdbc.sql("SELECT id FROM overtime_alerts WHERE interview_id=:i AND cycle_no=:c").param("i", iv.id())
                .param("c", reload().currentCycleNo()).query(UUID.class).single();
    }

    private void acknowledge() {
        alerts.acknowledge(alertId(), "DASHBOARD", Actor.user(principal(interviewer)), interviewer.id(), null);
    }

    private void overtimeAcknowledged() { deadlinePasses(); acknowledge(); }

    private int auditFor(AuditAction a) {
        return jdbc.sql("SELECT count(*) FROM audit_log WHERE action=:a AND interview_id=:i").param("a", a.name()).param("i", iv.id()).query(Integer.class).single();
    }

    // ---- start ---------------------------------------------------------------------------------------------------

    @Test
    void ownInterviewerStartsTheInterview() {
        Interview started = commands.start(iv.id(), principal(interviewer));
        assertThat(started.status()).isEqualTo(InterviewStatus.IN_INTERVIEW);
        assertThat(started.startedAt()).isNotNull();
        assertThat(started.deadlineAt()).as("starting does not move the deadline").isEqualTo(iv.deadlineAt());
        assertThat(audit(AuditAction.STARTED)).hasSize(1);
        assertThat(audit(AuditAction.STARTED).get(0).get("details").toString()).contains("\"manual\": true");
        assertThat(audit(AuditAction.STARTED).get(0)).containsEntry("actor_user_id", interviewer.id());
        assertThat(events.interviewTypes(iv.id())).containsExactly(InterviewEvent.Type.STARTED);
    }

    @Test
    void startIsIdempotent() {
        commands.start(iv.id(), principal(interviewer));
        Instant startedAt = reload().startedAt();
        events.clear();
        Interview again = commands.start(iv.id(), principal(interviewer));
        assertThat(again.status()).isEqualTo(InterviewStatus.IN_INTERVIEW);
        assertThat(again.startedAt()).isEqualTo(startedAt);
        assertThat(auditFor(AuditAction.STARTED)).isEqualTo(1);
        assertThat(events.interviewTypes(iv.id())).isEmpty();
    }

    @Test
    void anotherInterviewerGets404AndNothingChanges() {
        ApiException e = api(() -> commands.start(iv.id(), principal(other)));
        assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(reload().status()).isEqualTo(InterviewStatus.CHECKED_IN);
        assertThat(api(() -> commands.start(UUID.randomUUID(), principal(interviewer))).status()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(auditFor(AuditAction.STARTED)).isZero();
    }

    @Test
    void startFromAnyOtherStatusIs409InvalidState() {
        deadlinePasses(); // OVERTIME
        ApiException e = api(() -> commands.start(iv.id(), principal(interviewer)));
        assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(e.code()).isEqualTo("INVALID_STATE");
        commands.exit(iv.id(), null, principal(guard));
        assertThat(api(() -> commands.start(iv.id(), principal(interviewer))).code()).isEqualTo("INVALID_STATE");
    }

    @Test
    void autoStartIsSystemAuditedAndQuietlyIgnoredWhenNotApplicable() {
        commands.autoStart(iv.id());
        assertThat(reload().status()).isEqualTo(InterviewStatus.IN_INTERVIEW);
        assertThat(audit(AuditAction.STARTED).get(0).get("details").toString()).contains("\"manual\": false");
        assertThat(audit(AuditAction.STARTED).get(0)).containsEntry("actor_type", "SYSTEM");
        commands.autoStart(iv.id()); // already started
        commands.autoStart(UUID.randomUUID()); // unknown
        commands.exit(iv.id(), null, principal(guard));
        commands.autoStart(iv.id()); // exited
        assertThat(reload().status()).isEqualTo(InterviewStatus.EXITED);
        assertThat(auditFor(AuditAction.STARTED)).isEqualTo(1);
    }

    // ---- extend --------------------------------------------------------------------------------------------------

    @Test
    void extendNeedsAnAcknowledgedAlert() {
        ApiException early = api(() -> commands.extend(iv.id(), 0, principal(guard)));
        assertThat(early.code()).isEqualTo("EXTEND_NOT_ALLOWED"); // not even overtime yet
        deadlinePasses();
        ApiException unacked = api(() -> commands.extend(iv.id(), 0, principal(guard)));
        assertThat(unacked.status()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(unacked.code()).isEqualTo("EXTEND_NOT_ALLOWED");
        assertThat(unacked.getMessage()).contains("acknowledged");
        assertThat(reload().status()).isEqualTo(InterviewStatus.OVERTIME);
        assertThat(reload().extensionsUsed()).isZero();
        assertThat(count("SELECT count(*) FROM interview_extensions")).isZero();
    }

    @Test
    void extendAfterAcknowledgementSetsTheDeadlineToNowPlusExtensionMinutes() {
        overtimeAcknowledged();
        Instant before = clock.instant();
        Interview ext = commands.extend(iv.id(), 0, principal(guard));

        assertThat(ext.status()).isEqualTo(InterviewStatus.EXTENDED);
        assertThat(ext.extensionsUsed()).isEqualTo(1);
        assertThat(ext.currentCycleNo()).isEqualTo(1);
        assertThat(ext.deadlineAt()).isBetween(before.plus(Duration.ofMinutes(15)).minusNanos(1000), clock.instant().plus(Duration.ofMinutes(15)).plusNanos(1000));
        Map<String, Object> row = jdbc.sql("SELECT * FROM interview_extensions").query().singleRow();
        assertThat(row).containsEntry("extension_no", 1).containsEntry("minutes", 15).containsEntry("extended_by", guard.id());
        assertThat(((java.sql.Timestamp) row.get("previous_deadline")).toInstant()).isEqualTo(iv.deadlineAt());
        assertThat(((java.sql.Timestamp) row.get("new_deadline")).toInstant()).isEqualTo(ext.deadlineAt());
        assertThat(jdbc.sql("SELECT status || ':' || close_reason FROM overtime_alerts").query(String.class).single()).isEqualTo("CLOSED:EXTENDED");
        assertThat(audit(AuditAction.EXTENDED)).hasSize(1);
        assertThat(audit(AuditAction.EXTENDED).get(0).get("details").toString()).contains("\"extensionNo\": 1").contains("\"max\": 2");
        assertThat(events.interviewTypes(iv.id())).contains(InterviewEvent.Type.EXTENDED);
    }

    @Test
    void theExtensionLengthComesFromTheSetting() {
        putSetting("extension_minutes", "20");
        overtimeAcknowledged();
        Instant before = clock.instant();
        Interview ext = commands.extend(iv.id(), null, principal(guard));
        assertThat(Duration.between(before, ext.deadlineAt())).isEqualTo(Duration.ofMinutes(20));
    }

    @Test
    void aDoubleClickIsHarmlessWithExpectedExtensionsUsed() {
        overtimeAcknowledged();
        Interview first = commands.extend(iv.id(), 0, principal(guard));
        Interview second = commands.extend(iv.id(), 0, principal(guard)); // same click arrives again
        assertThat(second.extensionsUsed()).isEqualTo(1);
        assertThat(second.deadlineAt()).isEqualTo(first.deadlineAt());
        assertThat(count("SELECT count(*) FROM interview_extensions")).isEqualTo(1);
        assertThat(auditFor(AuditAction.EXTENDED)).isEqualTo(1);
        assertThat(events.interviewTypes(iv.id()).stream().filter(t -> t == InterviewEvent.Type.EXTENDED)).hasSize(1);
        // without the hint a repeated call is an ordinary (rejected) command: status is EXTENDED, not OVERTIME
        assertThat(api(() -> commands.extend(iv.id(), null, principal(guard))).code()).isEqualTo("EXTEND_NOT_ALLOWED");
    }

    @Test
    void manyParallelClicksProduceExactlyOneExtension() throws Exception {
        overtimeAcknowledged();
        int n = 8;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<Object>> fs = new ArrayList<>();
            for (int i = 0; i < n; i++) fs.add(pool.submit(() -> { go.await(); try { return commands.extend(iv.id(), 0, principal(guard)); } catch (ApiException e) { return e; } }));
            go.countDown();
            for (Future<Object> f : fs) assertThat(f.get()).as("every click is answered with the extended state").isInstanceOf(Interview.class);
        } finally { pool.shutdownNow(); }
        assertThat(reload().extensionsUsed()).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM interview_extensions")).isEqualTo(1);
        assertThat(auditFor(AuditAction.EXTENDED)).isEqualTo(1);
    }

    @Test
    void thirdExtensionIsRefusedAndTheSecondRunningOutTerminatesWithoutAnyoneClicking() {
        overtimeAcknowledged();
        commands.extend(iv.id(), 0, principal(guard));      // extension 1
        overtimeAcknowledged();
        commands.extend(iv.id(), 1, principal(guard));      // extension 2
        assertThat(reload().extensionsUsed()).isEqualTo(2);
        deadlinePasses();                                    // the 2nd extension ran out: no more cycles left
        assertThat(reload().status()).isEqualTo(InterviewStatus.TERMINATED);
        assertThat(reload().terminatedAt()).isNotNull();
        ApiException e = api(() -> commands.extend(iv.id(), 2, principal(guard)));
        assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(e.code()).isEqualTo("MAX_EXTENSIONS_REACHED");
        assertThat(count("SELECT count(*) FROM interview_extensions")).isEqualTo(2);
    }

    @Test
    void withMaxExtensionsZeroTheFirstDeadlineTerminatesAndExtendIsImpossible() {
        putSetting("max_extensions", "0");
        iv = checkIn(guard, interviewer, createRoom("Room 2"), 60);
        deadlinePasses();
        assertThat(reload().status()).isEqualTo(InterviewStatus.TERMINATED);
        assertThat(count("SELECT count(*) FROM overtime_alerts")).as("no alert cycle at all").isZero();
        assertThat(api(() -> commands.extend(iv.id(), 0, principal(guard))).code()).isEqualTo("MAX_EXTENSIONS_REACHED");
    }

    @Test
    void extendOfAnExitedOrUnknownInterview() {
        commands.exit(iv.id(), null, principal(guard));
        assertThat(api(() -> commands.extend(iv.id(), 0, principal(guard))).code()).isEqualTo("ALREADY_EXITED");
        assertThat(api(() -> commands.extend(UUID.randomUUID(), 0, principal(guard))).status()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    // ---- exit ----------------------------------------------------------------------------------------------------

    @Test
    void exitMarksTheCandidateOutNowAndClosesAnOpenAlert() {
        deadlinePasses(); // OVERTIME with an OPEN alert
        events.clear();
        Interview out = commands.exit(iv.id(), new InterviewCommandService.ExitRequest(null, "  left via side door "), principal(guard));
        assertThat(out.status()).isEqualTo(InterviewStatus.EXITED);
        assertThat(out.exitType()).isEqualTo("NORMAL");
        assertThat(out.statusAtExit()).isEqualTo("OVERTIME");
        assertThat(out.exitedBy()).isEqualTo(guard.id());
        assertThat(out.exitedAt()).isBetween(clock.instant().minusSeconds(2), clock.instant().plusSeconds(1));
        assertThat(out.exitTimeBackdated()).isFalse();
        assertThat(out.exitNote()).isEqualTo("left via side door");
        assertThat(jdbc.sql("SELECT status || ':' || close_reason FROM overtime_alerts").query(String.class).single()).isEqualTo("CLOSED:EXITED");
        assertThat(audit(AuditAction.EXITED)).hasSize(1);
        assertThat(audit(AuditAction.EXITED).get(0).get("details").toString()).contains("OVERTIME").contains("NORMAL");
        assertThat(auditFor(AuditAction.EXIT_BACKDATED)).isZero();
        assertThat(events.interviewTypes(iv.id())).containsExactly(InterviewEvent.Type.EXITED);
    }

    @Test
    void exitStatusAtExitIsRecordedForEveryStatus() {
        commands.start(iv.id(), principal(interviewer));
        Interview exited = commands.exit(iv.id(), null, principal(guard));
        assertThat(exited.statusAtExit()).isEqualTo("IN_INTERVIEW");
        assertThat(exited.exitNote()).isNull();

        Interview second = checkIn(guard, interviewer, createRoom("Room 2"), 60);
        clock.freezeAt(second.deadlineAt().plusSeconds(1));
        deadlines.onDeadline(second.id(), 0);
        clock.freezeAt(second.deadlineAt().plus(Duration.ofMinutes(1)));
        // no more extensions in this scenario: set the interview to its last cycle and let it terminate
        jdbc.sql("UPDATE interviews SET status='TERMINATED', terminated_at=now() WHERE id=:i").param("i", second.id()).update();
        assertThat(commands.exit(second.id(), null, principal(guard)).statusAtExit()).isEqualTo("TERMINATED");
    }

    @Test
    void exitIsIdempotent() {
        Interview first = commands.exit(iv.id(), null, principal(guard));
        events.clear();
        clock.advance(Duration.ofMinutes(5));
        Interview second = commands.exit(iv.id(), null, principal(admin));
        assertThat(second.exitedAt()).isEqualTo(first.exitedAt());
        assertThat(second.exitedBy()).isEqualTo(guard.id());
        assertThat(auditFor(AuditAction.EXITED)).isEqualTo(1);
        assertThat(events.interviewTypes(iv.id())).isEmpty();
    }

    @Test
    void exitTimeInTheFutureIsRejectedButFiveSecondsOfClockSkewIsTolerated() {
        Instant now = clock.instant();
        ApiException e = api(() -> commands.exit(iv.id(), new InterviewCommandService.ExitRequest(now.plusSeconds(30), null), principal(guard)));
        assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(e.code()).isEqualTo("EXIT_TIME_IN_FUTURE");
        assertThat(reload().status()).isEqualTo(InterviewStatus.CHECKED_IN);

        Interview ok = commands.exit(iv.id(), new InterviewCommandService.ExitRequest(clock.instant().plusSeconds(3), null), principal(guard));
        assertThat(ok.exitedAt()).as("clamped to now").isBefore(clock.instant().plusSeconds(1));
        assertThat(ok.exitTimeBackdated()).isFalse();
    }

    @Test
    void exitTimeBeforeCheckInIsRejected() {
        ApiException e = api(() -> commands.exit(iv.id(), new InterviewCommandService.ExitRequest(iv.checkedInAt().minusSeconds(1), null), principal(guard)));
        assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(e.code()).isEqualTo("EXIT_BEFORE_CHECKIN");
        assertThat(reload().status()).isEqualTo(InterviewStatus.CHECKED_IN);
        assertThat(auditFor(AuditAction.EXITED)).isZero();
    }

    @Test
    void aBackdatedExitIsStoredAsGivenFlaggedAndAudited() {
        clock.advance(Duration.ofMinutes(30));
        Instant given = clock.instant().minus(Duration.ofMinutes(20)); // after check-in, 20 min ago
        Interview out = commands.exit(iv.id(), new InterviewCommandService.ExitRequest(given, "forgot to tap"), principal(guard));
        assertThat(out.exitedAt()).isBetween(given.minusNanos(1000), given.plusNanos(1000)); // PostgreSQL stores microseconds
        assertThat(out.exitTimeBackdated()).isTrue();
        assertThat(out.exitNote()).isEqualTo("forgot to tap");
        assertThat(audit(AuditAction.EXIT_BACKDATED)).hasSize(1);
        assertThat(audit(AuditAction.EXITED).get(0).get("details").toString()).contains("\"backdated\": true");
    }

    @Test
    void theBackdatingThresholdIsSixtySeconds() {
        clock.advance(Duration.ofMinutes(10));
        Interview a = commands.exit(iv.id(), new InterviewCommandService.ExitRequest(clock.instant().minusSeconds(30), null), principal(guard));
        assertThat(a.exitTimeBackdated()).as("30 s ago is 'now'").isFalse();
        Interview second = checkIn(guard, interviewer, createRoom("Room 2"), 60);
        clock.advance(Duration.ofMinutes(5));
        Interview b = commands.exit(second.id(), new InterviewCommandService.ExitRequest(clock.instant().minusSeconds(75), null), principal(guard));
        assertThat(b.exitTimeBackdated()).as("75 s ago is backdated").isTrue();
    }

    @Test
    void exitOfAnUnknownInterviewIs404() {
        assertThat(api(() -> commands.exit(UUID.randomUUID(), null, principal(guard))).status()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    // ---- force exit / auto close ------------------------------------------------------------------------------------

    @Test
    void forceExitNeedsANote() {
        for (String note : new String[]{null, "", "   "}) {
            ApiException e = api(() -> commands.forceExit(iv.id(), note, principal(admin)));
            assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(e.code()).isEqualTo("NOTE_REQUIRED");
        }
        assertThat(reload().status()).isEqualTo(InterviewStatus.CHECKED_IN);
        assertThat(auditFor(AuditAction.ADMIN_FORCED_EXIT)).isZero();
    }

    @Test
    void forceExitByAdminIsAuditedAndNeverFlaggedBackdated() {
        Interview out = commands.forceExit(iv.id(), "  guard went home sick ", principal(admin));
        assertThat(out.status()).isEqualTo(InterviewStatus.EXITED);
        assertThat(out.exitType()).isEqualTo("ADMIN_FORCED");
        assertThat(out.exitedBy()).isEqualTo(admin.id());
        assertThat(out.exitNote()).isEqualTo("guard went home sick");
        assertThat(out.exitTimeBackdated()).isFalse();
        assertThat(audit(AuditAction.ADMIN_FORCED_EXIT)).hasSize(1);
        assertThat(audit(AuditAction.ADMIN_FORCED_EXIT).get(0).get("details").toString()).contains("guard went home sick");
        assertThat(auditFor(AuditAction.EXITED)).isEqualTo(1);
        // repeating is harmless: no second audit pair
        commands.forceExit(iv.id(), "again", principal(admin));
        assertThat(auditFor(AuditAction.ADMIN_FORCED_EXIT)).isEqualTo(1);
        assertThat(auditFor(AuditAction.EXITED)).isEqualTo(1);
        assertThat(api(() -> commands.forceExit(UUID.randomUUID(), "x", principal(admin))).status()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void autoCloseExitsAtTheBoundaryAsSystemAndClosesTheAlert() {
        deadlinePasses();
        Instant boundary = reload().checkedInAt().plusSeconds(30); // after check-in
        commands.autoClose(iv.id(), boundary);
        Interview out = reload();
        assertThat(out.status()).isEqualTo(InterviewStatus.EXITED);
        assertThat(out.exitType()).isEqualTo("AUTO_CLOSED");
        assertThat(out.exitedAt()).isBetween(boundary.minusNanos(1000), boundary.plusNanos(1000));
        assertThat(out.exitedBy()).isNull();
        assertThat(out.statusAtExit()).isEqualTo("OVERTIME");
        assertThat(out.exitTimeBackdated()).isFalse();
        assertThat(out.exitNote()).isEqualTo("Closed automatically at end of day");
        assertThat(audit(AuditAction.AUTO_CLOSED)).hasSize(1);
        assertThat(audit(AuditAction.AUTO_CLOSED).get(0)).containsEntry("actor_type", "SYSTEM");
        assertThat(jdbc.sql("SELECT status FROM overtime_alerts").query(String.class).single()).isEqualTo("CLOSED");
    }

    @Test
    void autoCloseWithABoundaryBeforeCheckInFallsBackToNowAndIgnoresClosedOrUnknownInterviews() {
        commands.autoClose(iv.id(), iv.checkedInAt().minusSeconds(3600));
        assertThat(reload().exitedAt()).isBetween(clock.instant().minusSeconds(2), clock.instant().plusSeconds(1));
        commands.autoClose(iv.id(), clock.instant());          // already exited: no-op
        commands.autoClose(UUID.randomUUID(), clock.instant()); // unknown: no-op
        assertThat(auditFor(AuditAction.AUTO_CLOSED)).isEqualTo(1);
    }

    // ---- left flag -----------------------------------------------------------------------------------------------

    @Test
    void leftFlagIsSetOnceByTheOwnInterviewerAndDoesNotChangeTheStatus() {
        Interview flagged = commands.setLeftFlag(iv.id(), principal(interviewer));
        assertThat(flagged.leftFlag()).isTrue();
        assertThat(flagged.status()).isEqualTo(InterviewStatus.CHECKED_IN);
        assertThat(events.interviewTypes(iv.id())).containsExactly(InterviewEvent.Type.UPDATED);
        events.clear();
        commands.setLeftFlag(iv.id(), principal(interviewer));
        assertThat(auditFor(AuditAction.LEFT_FLAG_SET)).isEqualTo(1);
        assertThat(events.interviewTypes(iv.id())).isEmpty();
    }

    @Test
    void leftFlagRulesOtherInterviewerExitedUnknown() {
        assertThat(api(() -> commands.setLeftFlag(iv.id(), principal(other))).status()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(reload().leftFlag()).isFalse();
        commands.exit(iv.id(), null, principal(guard));
        ApiException e = api(() -> commands.setLeftFlag(iv.id(), principal(interviewer)));
        assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(e.code()).isEqualTo("ALREADY_EXITED");
        assertThat(api(() -> commands.setLeftFlag(UUID.randomUUID(), principal(interviewer))).status()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    // ---- creation ------------------------------------------------------------------------------------------------

    @Test
    void createCheckedInCopiesSettingsAndNumbersRefsPerDay() {
        Interview second = checkIn(guard, interviewer, createRoom("Room 2"), 30);
        assertThat(iv.publicRef()).endsWith("-0001");
        assertThat(second.publicRef()).endsWith("-0002");
        assertThat(second.maxExtensions()).isEqualTo(2);
        assertThat(second.allottedMinutes()).isEqualTo(30);
        assertThat(Duration.between(second.checkedInAt(), second.deadlineAt())).isEqualTo(Duration.ofMinutes(30));
        assertThat(second.status()).isEqualTo(InterviewStatus.CHECKED_IN);
        assertThat(second.currentCycleNo()).isZero();
    }

    @Test
    void anAlertEventIsPublishedWhenTheDeadlineOpensTheAlertCycle() {
        deadlinePasses();
        assertThat(events.alertTypes(iv.id())).containsExactly(AlertEvent.Type.OPENED);
        assertThat(events.interviewTypes(iv.id())).contains(InterviewEvent.Type.OVERTIME);
        assertThat(currentAlert().status()).isEqualTo(OvertimeAlert.Status.OPEN);
    }
}
