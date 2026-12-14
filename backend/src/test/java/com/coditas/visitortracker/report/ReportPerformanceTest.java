package com.coditas.visitortracker.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** FR-RP-9: every report answers in under 3 seconds for a year of data (about 70 000 interviews, with alerts). */
class ReportPerformanceTest extends ReportTestBase {
    @Test
    void aYearOfDataIsReportedInUnderThreeSeconds() throws Exception {
        UUID cand = createCandidate("Perf Candidate", null, null);
        jdbc.sql("""
                INSERT INTO interviews (public_ref, client_request_id, candidate_id, position, interviewer_id, room_id, checked_in_by, status,
                       allotted_minutes, max_extensions, extensions_used, deadline_at, checked_in_at, exited_at, exit_type, status_at_exit, overtime_started_at)
                SELECT 'PERF-' || g, gen_random_uuid(), :cand, 'Role ' || (g % 12), CASE WHEN g % 2 = 0 THEN :a ELSE :b END, CASE WHEN g % 3 = 0 THEN :r1 ELSE :r2 END,
                       :guard, 'EXITED', 60, 2, g % 3, t + interval '60 minutes', t, t + (20 + g % 50) * interval '1 minute',
                       CASE WHEN g % 40 = 0 THEN 'AUTO_CLOSED' ELSE 'NORMAL' END, 'IN_INTERVIEW', CASE WHEN g % 5 = 0 THEN t + interval '60 minutes' END
                FROM (SELECT g, timestamptz '2026-01-01 00:00+05:30' + (g % 360) * interval '1 day' + (g % 600) * interval '1 minute' AS t
                      FROM generate_series(1, 70000) g) s
                """).param("cand", cand).param("a", ivy.id()).param("b", oscar.id()).param("r1", roomA).param("r2", roomB).param("guard", guard.id()).update();
        jdbc.sql("""
                INSERT INTO overtime_alerts (interview_id, cycle_no, status, opened_at, reminder_interval_seconds, max_reminders, escalate_after_reminders,
                                             ack_token_hash, acknowledged_at, ack_method)
                SELECT id, 1, 'ACKNOWLEDGED', overtime_started_at, 60, 5, 3, gen_random_uuid()::text, overtime_started_at + interval '4 minutes', 'DASHBOARD'
                FROM interviews WHERE overtime_started_at IS NOT NULL
                """).update();
        jdbc.sql("ANALYZE interviews").update();
        jdbc.sql("ANALYZE overtime_alerts").update();
        assertThat(count("SELECT count(*) FROM interviews")).isEqualTo(70000);

        for (String e : new String[]{"summary", "by-interviewer", "by-room", "by-position", "by-day", "response-times"}) {
            long t0 = System.nanoTime();
            getAs(admin, "/api/admin/reports/" + e, "from", "2026-01-01", "to", "2026-12-31").andExpect(status().isOk());
            long ms = (System.nanoTime() - t0) / 1_000_000;
            System.out.println("PERF " + e + " over 70000 interviews: " + ms + " ms");
            assertThat(ms).as(e).isLessThan(3000);
        }
        getAs(admin, "/api/admin/reports/summary", "from", "2026-01-01", "to", "2026-12-31").andExpect(jsonPath("$.stats.interviews").value(70000));
    }
}
