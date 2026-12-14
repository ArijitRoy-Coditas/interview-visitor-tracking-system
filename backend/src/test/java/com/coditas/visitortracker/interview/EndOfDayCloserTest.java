package com.coditas.visitortracker.interview;

import static org.assertj.core.api.Assertions.assertThat;

import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.support.IntegrationTestBase;
import com.coditas.visitortracker.user.Role;
import com.coditas.visitortracker.user.UserRow;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Company timezone Asia/Kolkata (UTC+5:30), end-of-day boundary 23:30 local = 18:00 UTC. */
class EndOfDayCloserTest extends IntegrationTestBase {
    @Autowired EndOfDayCloser closer;
    UserRow guard, interviewer;
    int room = 0;

    @BeforeEach
    void setUp() {
        guard = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com");
        interviewer = createUser(Role.INTERVIEWER, "Ivy Interviewer", "ivy.iv@example.com");
    }

    private Interview checkInAt(String utc) {
        clock.freezeAt(Instant.parse(utc));
        return checkIn(guard, interviewer, createRoom("Room " + (++room)), 60);
    }

    private Interview reload(Interview iv) { return interviewRepo.find(iv.id()).orElseThrow(); }

    @Test
    void closesOnlyWhatWasCheckedInBeforeTheMostRecentBoundary() {
        Interview before = checkInAt("2026-03-10T12:00:00Z");     // 17:30 IST on the 10th: before yesterday's 23:30 IST
        Interview justBefore = checkInAt("2026-03-10T17:59:00Z"); // 23:29 IST
        Interview after = checkInAt("2026-03-10T18:01:00Z");      // 23:31 IST: belongs to the next day's run
        Interview today = checkInAt("2026-03-11T05:00:00Z");      // 10:30 IST on the 11th

        clock.freezeAt(Instant.parse("2026-03-11T10:00:00Z"));    // 15:30 IST on the 11th -> boundary is 2026-03-10 23:30 IST
        assertThat(closer.closeOverdue()).isEqualTo(2);

        assertThat(reload(before).status()).isEqualTo(InterviewStatus.EXITED);
        assertThat(reload(justBefore).status()).isEqualTo(InterviewStatus.EXITED);
        assertThat(reload(after).status()).isEqualTo(InterviewStatus.CHECKED_IN);
        assertThat(reload(today).status()).isEqualTo(InterviewStatus.CHECKED_IN);

        Interview closed = reload(before);
        assertThat(closed.exitType()).isEqualTo("AUTO_CLOSED");
        assertThat(closed.exitedAt()).isEqualTo(Instant.parse("2026-03-10T18:00:00Z"));
        assertThat(closed.exitedBy()).isNull();
        assertThat(auditCount(AuditAction.AUTO_CLOSED)).isEqualTo(2);

        assertThat(closer.closeOverdue()).as("second run finds nothing left").isZero();
    }

    @Test
    void afterTodaysBoundaryTodaysEarlierCheckInsAreClosedToo() {
        Interview today = checkInAt("2026-03-11T05:00:00Z");
        Interview late = checkInAt("2026-03-11T18:10:00Z"); // 23:40 IST, after the boundary
        clock.freezeAt(Instant.parse("2026-03-11T18:05:00Z")); // 23:35 IST
        assertThat(closer.closeOverdue()).isEqualTo(1);
        assertThat(reload(today).status()).isEqualTo(InterviewStatus.EXITED);
        assertThat(reload(today).exitedAt()).isEqualTo(Instant.parse("2026-03-11T18:00:00Z"));
        assertThat(reload(late).status()).as("checked in after the boundary").isEqualTo(InterviewStatus.CHECKED_IN);
    }

    @Test
    void theBoundaryFollowsTheEodCloseTimeSetting() {
        putSetting("eod_close_time", "20:00"); // 14:30 UTC
        Interview morning = checkInAt("2026-03-11T04:00:00Z"); // 09:30 IST
        Interview afternoon = checkInAt("2026-03-11T14:40:00Z"); // 20:10 IST
        clock.freezeAt(Instant.parse("2026-03-11T15:00:00Z"));   // 20:30 IST: today's boundary 20:00 IST has passed
        assertThat(closer.closeOverdue()).isEqualTo(1);
        assertThat(reload(morning).status()).isEqualTo(InterviewStatus.EXITED);
        assertThat(reload(morning).exitedAt()).isEqualTo(Instant.parse("2026-03-11T14:30:00Z"));
        assertThat(reload(afternoon).status()).isEqualTo(InterviewStatus.CHECKED_IN);
    }

    @Test
    void theBoundaryFollowsTheCompanyTimezoneSetting() {
        putSetting("company_timezone", "UTC");
        Interview iv = checkInAt("2026-03-10T22:00:00Z"); // 22:00 UTC, before 23:30 UTC
        clock.freezeAt(Instant.parse("2026-03-11T08:00:00Z"));
        assertThat(closer.closeOverdue()).isEqualTo(1);
        assertThat(reload(iv).exitedAt()).isEqualTo(Instant.parse("2026-03-10T23:30:00Z"));
    }

    @Test
    void exitedInterviewsAreLeftAlone() {
        Interview iv = checkInAt("2026-03-10T12:00:00Z");
        commands.exit(iv.id(), null, principal(guard));
        clock.freezeAt(Instant.parse("2026-03-11T10:00:00Z"));
        assertThat(closer.closeOverdue()).isZero();
        assertThat(reload(iv).exitType()).isEqualTo("NORMAL");
    }

    @Test
    void anOvertimeOrTerminatedInterviewIsClosedAndRecordsItsStatus() {
        Interview iv = checkInAt("2026-03-10T12:00:00Z");
        jdbc.sql("UPDATE interviews SET status='TERMINATED', terminated_at=now() WHERE id=:i").param("i", iv.id()).update();
        clock.freezeAt(Instant.parse("2026-03-11T10:00:00Z"));
        assertThat(closer.closeOverdue()).isEqualTo(1);
        assertThat(reload(iv).statusAtExit()).isEqualTo("TERMINATED");
    }
}
