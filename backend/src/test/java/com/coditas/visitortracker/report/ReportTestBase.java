package com.coditas.visitortracker.report;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.coditas.visitortracker.support.IntegrationTestBase;
import com.coditas.visitortracker.user.Role;
import com.coditas.visitortracker.user.UserRow;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Shared fixtures of the Module 09 tests: the "golden dataset", ten interviews of 10 March 2026 (company zone Asia/Kolkata, UTC+05:30)
 * with hand-calculated results, plus one interview just after midnight of 11 March that must stay out of a 10 March report.
 *
 * <pre>
 *  #   interviewer room position    check-in  exit   how it ended             overtime terminated ext
 *  1   Ivy         A    Java Dev    10:00     10:30  NORMAL (30 min)
 *  2   Ivy         A    Java Dev    11:00     11:50  NORMAL (50 min)          yes                  1   alert acked after 120 s by e-mail link
 *  3   Ivy         B    QA          12:00     13:00  NORMAL (60 min)          yes      yes         2   alert escalated, acked after 300 s on the dashboard
 *  4   Oscar       A    QA          09:00     09:20  NORMAL (20 min)
 *  5   Oscar       B    Java Dev    14:00     15:10  NORMAL (70 min)          yes                  1   alert exhausted, never acknowledged
 *  6   Oscar       B    java dev    15:00     23:59  AUTO_CLOSED (excluded)   yes      yes         2   alert 1 exhausted+escalated; alert 2 acked by an admin after 600 s
 *  7   Ivy         A    QA          16:00     17:00  ADMIN_FORCED (excluded)
 *  8   Oscar       A    QA          16:30     17:00  NORMAL but back-dated (excluded)
 *  9   Ivy         B    Designer    18:00     -      still inside (open)
 *  9b  Ivy         A    Designer    00:10     00:40  NORMAL (30 min), UTC date is 9 March
 *  10  Oscar       A    Designer    11 Mar 00:30  00:50  NORMAL (20 min), UTC date is 10 March
 * </pre>
 */
abstract class ReportTestBase extends IntegrationTestBase {
    @Autowired MockMvc mvc;
    UserRow admin, guard, ivy, oscar;
    UUID roomA, roomB;
    private int seq = 0;

    @BeforeEach
    void setUpUsers() {
        admin = createUser(Role.ADMIN, "Ada Admin", "ada.min@example.com");
        guard = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com");
        ivy = createUser(Role.INTERVIEWER, "Ivy Interviewer", "ivy.iv@example.com");
        oscar = createUser(Role.INTERVIEWER, "Oscar Other", "oscar.other@example.com");
        roomA = createRoom("Room A");
        roomB = createRoom("Room B");
    }

    MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, UserRow u) { return b.with(authentication(authToken(u))).with(csrf()); }

    ResultActions getAs(UserRow u, String path, String... kv) throws Exception {
        MockHttpServletRequestBuilder b = as(get(path), u);
        for (int i = 0; i < kv.length; i += 2) b.param(kv[i], kv[i + 1]);
        return mvc.perform(b);
    }

    static String[] concat(String[] a, String... b) {
        String[] out = new String[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    /** One interview row written directly, with exactly the times the test wants. Times are "2026-03-10 10:00+05:30" style. */
    UUID seed(String candidate, UserRow interviewer, UUID room, String position, String checkedIn, String exited, String exitType, boolean backdated,
              String overtime, String terminated, int extensions, String status) {
        UUID cand = createCandidate(candidate, "9000000" + String.format("%03d", ++seq), "c" + seq + "@mail.test");
        return jdbc.sql("""
                INSERT INTO interviews (public_ref, client_request_id, candidate_id, position, interviewer_id, room_id, checked_in_by, status,
                       allotted_minutes, max_extensions, extensions_used, deadline_at, checked_in_at, exited_at, exit_type, status_at_exit,
                       exit_time_backdated, overtime_started_at, terminated_at)
                VALUES (:ref, gen_random_uuid(), :cand, :pos, :iv, :room, :guard, :status, 30, 2, :ext,
                        CAST(:cin AS timestamptz) + interval '30 minutes', CAST(:cin AS timestamptz), CAST(:out AS timestamptz), :type,
                        CASE WHEN CAST(:out AS timestamptz) IS NULL THEN NULL WHEN CAST(:over AS timestamptz) IS NOT NULL THEN 'OVERTIME' ELSE 'IN_INTERVIEW' END,
                        :back, CAST(:over AS timestamptz), CAST(:term AS timestamptz))
                RETURNING id
                """).param("ref", "IV-T-" + String.format("%04d", seq)).param("cand", cand).param("pos", position).param("iv", interviewer.id())
                .param("room", room).param("guard", guard.id()).param("status", status).param("ext", extensions).param("cin", checkedIn)
                .param("out", exited).param("type", exitType).param("back", backdated).param("over", overtime).param("term", terminated)
                .query(UUID.class).single();
    }

    void alert(UUID interview, int cycle, String opened, String acknowledged, String method, boolean escalated, boolean exhausted) {
        jdbc.sql("""
                INSERT INTO overtime_alerts (interview_id, cycle_no, status, opened_at, reminder_interval_seconds, max_reminders, escalate_after_reminders,
                                             ack_token_hash, acknowledged_at, ack_method, escalated_at, exhausted_at)
                VALUES (:i, :c, CASE WHEN CAST(:ack AS timestamptz) IS NULL THEN 'CLOSED' ELSE 'ACKNOWLEDGED' END, CAST(:o AS timestamptz), 60, 5, 3, :h,
                        CAST(:ack AS timestamptz), :m, CASE WHEN :e THEN CAST(:o AS timestamptz) + interval '3 minutes' END,
                        CASE WHEN :x THEN CAST(:o AS timestamptz) + interval '5 minutes' END)
                """).param("i", interview).param("c", cycle).param("o", opened).param("ack", acknowledged).param("h", UUID.randomUUID().toString())
                .param("m", method).param("e", escalated).param("x", exhausted).update();
    }

    /** The golden dataset described above. */
    void seedGolden() {
        String d = "2026-03-10 ";
        seed("Cand One", ivy, roomA, "Java Dev", d + "10:00+05:30", d + "10:30+05:30", "NORMAL", false, null, null, 0, "EXITED");
        UUID two = seed("Cand Two", ivy, roomA, "Java Dev", d + "11:00+05:30", d + "11:50+05:30", "NORMAL", false, d + "11:30+05:30", null, 1, "EXITED");
        alert(two, 1, d + "11:30+05:30", d + "11:32+05:30", "EMAIL_LINK", false, false);
        UUID three = seed("Cand Three", ivy, roomB, "QA", d + "12:00+05:30", d + "13:00+05:30", "NORMAL", false, d + "12:30+05:30", d + "12:50+05:30", 2, "EXITED");
        alert(three, 1, d + "12:30+05:30", d + "12:35+05:30", "DASHBOARD", true, false);
        seed("Cand Four", oscar, roomA, "QA", d + "09:00+05:30", d + "09:20+05:30", "NORMAL", false, null, null, 0, "EXITED");
        UUID five = seed("Cand Five", oscar, roomB, "Java Dev", d + "14:00+05:30", d + "15:10+05:30", "NORMAL", false, d + "14:30+05:30", null, 1, "EXITED");
        alert(five, 1, d + "14:30+05:30", null, null, false, true);
        UUID six = seed("Cand Six", oscar, roomB, "java dev", d + "15:00+05:30", d + "23:59+05:30", "AUTO_CLOSED", false, d + "15:30+05:30", d + "15:50+05:30", 2, "EXITED");
        alert(six, 1, d + "15:30+05:30", null, null, true, true);
        alert(six, 2, d + "15:40+05:30", d + "15:50+05:30", "ADMIN_ON_BEHALF", false, false);
        seed("Cand Seven", ivy, roomA, "QA", d + "16:00+05:30", d + "17:00+05:30", "ADMIN_FORCED", false, null, null, 0, "EXITED");
        seed("Cand Eight", oscar, roomA, "QA", d + "16:30+05:30", d + "17:00+05:30", "NORMAL", true, null, null, 0, "EXITED");
        seed("Cand Nine", ivy, roomB, "Designer", d + "18:00+05:30", null, null, false, null, null, 0, "CHECKED_IN");
        seed("Cand Nine B", ivy, roomA, "Designer", d + "00:10+05:30", d + "00:40+05:30", "NORMAL", false, null, null, 0, "EXITED");
        seed("Cand Ten", oscar, roomA, "Designer", "2026-03-11 00:30+05:30", "2026-03-11 00:50+05:30", "NORMAL", false, null, null, 0, "EXITED");
    }

    static final String[] DAY = {"from", "2026-03-10", "to", "2026-03-10"};
}
