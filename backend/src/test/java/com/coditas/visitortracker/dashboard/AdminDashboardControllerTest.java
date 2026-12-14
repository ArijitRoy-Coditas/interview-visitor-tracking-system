package com.coditas.visitortracker.dashboard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.coditas.visitortracker.interview.Interview;
import com.coditas.visitortracker.support.IntegrationTestBase;
import com.coditas.visitortracker.user.Role;
import com.coditas.visitortracker.user.UserRow;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Module 08, Admin side, against the real database: role wall, KPI definitions, filters, sorting, paging, needs-review, detail. */
class AdminDashboardControllerTest extends IntegrationTestBase {
    @Autowired MockMvc mvc;
    UserRow admin, guard, ivy, oscar;
    UUID roomA, roomB;

    @BeforeEach
    void setUp() {
        admin = createUser(Role.ADMIN, "Ada Admin", "ada.min@example.com");
        guard = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com");
        ivy = createUser(Role.INTERVIEWER, "Ivy Interviewer", "ivy.iv@example.com");
        oscar = createUser(Role.INTERVIEWER, "Oscar Other", "oscar.other@example.com");
        roomA = createRoom("Room 1A");
        roomB = createRoom("Room 2B");
    }

    // ---- helpers ---------------------------------------------------------------------------------------------------

    private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, UserRow u) { return b.with(authentication(authToken(u))).with(csrf()); }

    private ResultActions getAs(UserRow u, String path, String... kv) throws Exception {
        MockHttpServletRequestBuilder b = as(get(path), u);
        for (int i = 0; i < kv.length; i += 2) b.param(kv[i], kv[i + 1]);
        return mvc.perform(b);
    }

    private ResultActions admin(String path, String... kv) throws Exception { return getAs(admin, path, kv).andExpect(status().isOk()); }

    private Interview in(UserRow interviewer, UUID room) { return checkIn(guard, interviewer, room, 60); }

    private void set(Interview iv, String column, Object value) {
        jdbc.sql("UPDATE interviews SET " + column + " = :v WHERE id = :id").param("v", value).param("id", iv.id()).update();
    }

    private void setStatus(Interview iv, String status) { set(iv, "status", status); }

    private void checkedInAt(Interview iv, String instant) {
        jdbc.sql("UPDATE interviews SET checked_in_at = CAST(:t AS timestamptz) WHERE id = :id").param("t", instant).param("id", iv.id()).update();
    }

    private void exit(Interview iv, String exitType) {
        jdbc.sql("UPDATE interviews SET status = 'EXITED', exited_at = now(), exit_type = :t WHERE id = :id").param("t", exitType).param("id", iv.id()).update();
    }

    private UUID alert(Interview iv, int cycle, String status, boolean exhausted) {
        return jdbc.sql("""
                INSERT INTO overtime_alerts (interview_id, cycle_no, status, opened_at, reminder_interval_seconds, max_reminders, escalate_after_reminders,
                                             ack_token_hash, exhausted_at, reminders_sent)
                VALUES (:i, :c, :s, now(), 60, 5, 3, :h, CASE WHEN :x THEN now() END, 2) RETURNING id
                """).param("i", iv.id()).param("c", cycle).param("s", status).param("h", UUID.randomUUID().toString()).param("x", exhausted)
                .query(UUID.class).single();
    }

    private UUID email(Interview iv, String status, UUID relatedTo) {
        return jdbc.sql("""
                INSERT INTO email_outbox (type, interview_id, to_address, subject, status, idempotency_key, related_email_id, attempts)
                VALUES ('OVERTIME_ALERT', :i, 'ivy.iv@example.com', 'Overtime', :s, :k, :r, 1) RETURNING id
                """).param("i", iv.id()).param("s", status).param("k", UUID.randomUUID().toString()).param("r", relatedTo)
                .query(UUID.class).single();
    }

    private String candidateOf(Interview iv) {
        return jdbc.sql("SELECT c.full_name FROM candidates c JOIN interviews i ON i.candidate_id = c.id WHERE i.id = :id").param("id", iv.id()).query(String.class).single();
    }

    private void rename(Interview iv, String name) {
        jdbc.sql("UPDATE candidates SET full_name = :n WHERE id = (SELECT candidate_id FROM interviews WHERE id = :id)").param("n", name).param("id", iv.id()).update();
    }

    // ---- role wall -------------------------------------------------------------------------------------------------

    @Test
    void onlyAdminsMayCallAnyAdminReadEndpoint() throws Exception {
        Interview iv = in(ivy, roomA);
        for (String path : new String[]{"/api/admin/dashboard", "/api/admin/interviews", "/api/admin/interviews/needs-review", "/api/admin/interviews/" + iv.id()}) {
            getAs(guard, path).andExpect(status().isForbidden());
            getAs(ivy, path).andExpect(status().isForbidden());
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            getAs(admin, path).andExpect(status().isOk());
        }
    }

    // ---- KPI tiles -------------------------------------------------------------------------------------------------

    @Test
    void kpisFollowTheirDefinitions() throws Exception {
        admin("/api/admin/dashboard").andExpect(jsonPath("$.insideNow").value(0)).andExpect(jsonPath("$.overtime").value(0))
                .andExpect(jsonPath("$.terminated").value(0)).andExpect(jsonPath("$.checkInsToday").value(0))
                .andExpect(jsonPath("$.emailsFailed").value(0)).andExpect(jsonPath("$.unacknowledgedAlerts").value(0));

        Interview inside = in(ivy, roomA), overtimeOpen = in(ivy, roomB), overtimeAcked = in(oscar, roomA), extended = in(oscar, roomB),
                terminated = in(ivy, roomA), exited = in(oscar, roomA), yesterday = in(ivy, roomA);
        setStatus(overtimeOpen, "OVERTIME");
        alert(overtimeOpen, 1, "OPEN", false);
        setStatus(overtimeAcked, "OVERTIME");
        alert(overtimeAcked, 1, "ACKNOWLEDGED", false);
        setStatus(extended, "EXTENDED");
        setStatus(terminated, "TERMINATED");
        alert(terminated, 1, "CLOSED", true);
        exit(exited, "NORMAL");
        alert(exited, 1, "OPEN", false); // an alert that was left OPEN on an exited interview must not count as unacknowledged
        checkedInAt(yesterday, Instant.now().minusSeconds(3 * 24 * 3600).toString());
        setStatus(yesterday, "EXITED");

        admin("/api/admin/dashboard")
                .andExpect(jsonPath("$.insideNow").value(5))            // everything not exited: inside, 2x overtime, extended, terminated
                .andExpect(jsonPath("$.overtime").value(2))             // status OVERTIME only (same as the Guard counter)
                .andExpect(jsonPath("$.terminated").value(1))
                .andExpect(jsonPath("$.checkInsToday").value(6))        // all but the one checked in 3 days ago
                .andExpect(jsonPath("$.unacknowledgedAlerts").value(1))
                .andExpect(jsonPath("$.serverNow").exists());
    }

    @Test
    void checkInsTodayIsTheCompanyDayNotTheUtcDay() throws Exception {
        putSetting("company_timezone", "Pacific/Kiritimati"); // UTC+14: its "today" starts at 10:00 UTC the previous UTC day
        Instant now = Instant.now();
        java.time.ZoneId zone = java.time.ZoneId.of("Pacific/Kiritimati");
        Instant startOfCompanyDay = now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant();
        Interview justAfterStart = in(ivy, roomA), justBeforeStart = in(ivy, roomB);
        checkedInAt(justAfterStart, startOfCompanyDay.plusSeconds(1).toString());
        checkedInAt(justBeforeStart, startOfCompanyDay.minusSeconds(1).toString());
        admin("/api/admin/dashboard").andExpect(jsonPath("$.checkInsToday").value(1));
    }

    @Test
    void emailsFailedCountsOnlyRecentUnresolvedFailures() throws Exception {
        Interview iv = in(ivy, roomA);
        email(iv, "FAILED", null);                                         // nobody sent it again: counts
        UUID failedThenSent = email(iv, "FAILED", null);
        email(iv, "SENT", failedThenSent);                                 // a re-send went out: resolved
        UUID failedThenPending = email(iv, "FAILED", null);
        email(iv, "PENDING", failedThenPending);                           // a re-send is on its way: resolved for now
        email(iv, "SENT", null);
        UUID old = email(iv, "FAILED", null);
        jdbc.sql("UPDATE email_outbox SET created_at = now() - interval '8 days' WHERE id = :id").param("id", old).update();
        admin("/api/admin/dashboard").andExpect(jsonPath("$.emailsFailed").value(1));
    }

    // ---- table: filters --------------------------------------------------------------------------------------------

    @Test
    void searchReturnsFullCardsWithTheTotalAndNoFiltersMeansEverythingIncludingExited() throws Exception {
        Interview a = in(ivy, roomA), b = in(oscar, roomB);
        exit(b, "NORMAL");
        admin("/api/admin/interviews").andExpect(jsonPath("$.total").value(2)).andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.page").value(0)).andExpect(jsonPath("$.size").value(25))
                .andExpect(jsonPath("$.items[?(@.id=='" + a.id() + "')].interviewerName").value(contains("Ivy Interviewer")))
                .andExpect(jsonPath("$.items[?(@.id=='" + a.id() + "')].roomName").value(contains("Room 1A")))
                .andExpect(jsonPath("$.items[?(@.id=='" + a.id() + "')].ref").value(contains(a.publicRef())));
    }

    @Test
    void filtersByInterviewerRoomAndStatusAndTheyAreAnded() throws Exception {
        Interview a = in(ivy, roomA), b = in(ivy, roomB), c = in(oscar, roomA), d = in(oscar, roomB);
        setStatus(b, "OVERTIME");
        setStatus(c, "TERMINATED");
        exit(d, "NORMAL");
        admin("/api/admin/interviews", "interviewerId", ivy.id().toString()).andExpect(jsonPath("$.total").value(2));
        admin("/api/admin/interviews", "roomId", roomA.toString()).andExpect(jsonPath("$.total").value(2));
        admin("/api/admin/interviews", "status", "OVERTIME").andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].id").value(b.id().toString()));
        admin("/api/admin/interviews", "status", "OVERTIME,TERMINATED").andExpect(jsonPath("$.total").value(2));
        admin("/api/admin/interviews", "status", " overtime , terminated ,").andExpect(jsonPath("$.total").value(2)); // tolerant of case/blanks
        admin("/api/admin/interviews", "status", "EXITED").andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].id").value(d.id().toString()));
        admin("/api/admin/interviews", "interviewerId", oscar.id().toString(), "roomId", roomA.toString()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(c.id().toString()));
        admin("/api/admin/interviews", "interviewerId", ivy.id().toString(), "status", "TERMINATED").andExpect(jsonPath("$.total").value(0));
        admin("/api/admin/interviews", "interviewerId", UUID.randomUUID().toString()).andExpect(jsonPath("$.total").value(0));
        assertThat(a).isNotNull();
    }

    @Test
    void searchTextMatchesNameRefAndPositionCaseInsensitivelyAndTreatsWildcardsLiterally() throws Exception {
        Interview a = in(ivy, roomA), b = in(ivy, roomB), c = in(ivy, roomA);
        rename(a, "Asha Verma");
        rename(b, "Rahul 100% Shah");
        rename(c, "Neha_Rao");
        admin("/api/admin/interviews", "q", "asha").andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].id").value(a.id().toString()));
        admin("/api/admin/interviews", "q", "VERMA").andExpect(jsonPath("$.total").value(1));
        admin("/api/admin/interviews", "q", a.publicRef()).andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].id").value(a.id().toString()));
        admin("/api/admin/interviews", "q", "developer").andExpect(jsonPath("$.total").value(3));        // the position
        admin("/api/admin/interviews", "q", "100%").andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].id").value(b.id().toString()));
        admin("/api/admin/interviews", "q", "%").andExpect(jsonPath("$.total").value(1));                  // a literal %, not "match everything"
        admin("/api/admin/interviews", "q", "Neha_").andExpect(jsonPath("$.total").value(1));
        admin("/api/admin/interviews", "q", "Neha?").andExpect(jsonPath("$.total").value(0));
        admin("/api/admin/interviews", "q", "N_ha").andExpect(jsonPath("$.total").value(0));              // _ is literal: it must not match the "e" of "Neha"
        admin("/api/admin/interviews", "q", "\\").andExpect(jsonPath("$.total").value(0));                // a lone backslash must not break the query
        admin("/api/admin/interviews", "q", "   ").andExpect(jsonPath("$.total").value(3));               // blank = no filter
    }

    @Test
    void dateRangeIsWholeCompanyDaysInclusiveOfBothEnds() throws Exception {
        // company timezone Asia/Kolkata (UTC+5:30): 2026-03-10 runs from 2026-03-09T18:30Z to 2026-03-10T18:30Z
        Interview before = in(ivy, roomA), start = in(ivy, roomA), end = in(ivy, roomA), after = in(ivy, roomA);
        checkedInAt(before, "2026-03-09T18:29:59Z");
        checkedInAt(start, "2026-03-09T18:30:00Z");
        checkedInAt(end, "2026-03-10T18:29:59Z");
        checkedInAt(after, "2026-03-10T18:30:00Z");
        admin("/api/admin/interviews", "from", "2026-03-10", "to", "2026-03-10").andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[*].id").value(containsInAnyOrder(start.id().toString(), end.id().toString())));
        admin("/api/admin/interviews", "from", "2026-03-10").andExpect(jsonPath("$.total").value(3));
        admin("/api/admin/interviews", "to", "2026-03-10").andExpect(jsonPath("$.total").value(3));
        admin("/api/admin/interviews", "from", "2026-03-11").andExpect(jsonPath("$.total").value(1));
        admin("/api/admin/interviews", "from", "2026-03-12").andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void anUnknownStatusOrSortIsA400NotASqlError() throws Exception {
        in(ivy, roomA);
        getAs(admin, "/api/admin/interviews", "status", "FLYING").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("BAD_STATUS"));
        getAs(admin, "/api/admin/interviews", "sort", "password,asc").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("BAD_SORT"));
        getAs(admin, "/api/admin/interviews", "sort", "candidate;DROP TABLE interviews,asc").andExpect(status().isBadRequest());
        getAs(admin, "/api/admin/interviews", "sort", "candidate,sideways").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("BAD_SORT"));
        assertThat(count("SELECT count(*) FROM interviews")).isEqualTo(1);
    }

    // ---- table: sort and paging --------------------------------------------------------------------------------------

    @Test
    void sortsByNewestCheckInByDefaultAndByTheWhitelistedColumns() throws Exception {
        Interview a = in(oscar, roomB), b = in(ivy, roomA), c = in(ivy, roomB);
        rename(a, "Zed Zimmer");
        rename(b, "adam Archer");   // lower-case first letter: sorting must ignore case
        rename(c, "Mia Moss");
        checkedInAt(a, "2026-03-10T08:00:00Z");
        checkedInAt(b, "2026-03-10T09:00:00Z");
        checkedInAt(c, "2026-03-10T10:00:00Z");
        admin("/api/admin/interviews").andExpect(jsonPath("$.items[*].id").value(contains(c.id().toString(), b.id().toString(), a.id().toString())));
        admin("/api/admin/interviews", "sort", "checkedInAt,asc").andExpect(jsonPath("$.items[*].id").value(contains(a.id().toString(), b.id().toString(), c.id().toString())));
        admin("/api/admin/interviews", "sort", "candidate,asc").andExpect(jsonPath("$.items[*].candidateName").value(contains("adam Archer", "Mia Moss", "Zed Zimmer")));
        admin("/api/admin/interviews", "sort", "candidate,desc").andExpect(jsonPath("$.items[*].candidateName").value(contains("Zed Zimmer", "Mia Moss", "adam Archer")));
        admin("/api/admin/interviews", "sort", "room,asc").andExpect(jsonPath("$.items[0].roomName").value("Room 1A"));
        admin("/api/admin/interviews", "sort", "interviewer,desc").andExpect(jsonPath("$.items[0].interviewerName").value("Oscar Other"));
        admin("/api/admin/interviews", "sort", "ref,asc").andExpect(jsonPath("$.items[0].ref").value(a.publicRef()));
    }

    @Test
    void sortingByStatusPutsTheMostUrgentFirstAndExitedLast() throws Exception {
        Interview checkedIn = in(ivy, roomA), inInterview = in(ivy, roomA), overtime = in(ivy, roomA), extended = in(ivy, roomA),
                terminated = in(ivy, roomA), exited = in(ivy, roomA);
        setStatus(inInterview, "IN_INTERVIEW");
        setStatus(overtime, "OVERTIME");
        setStatus(extended, "EXTENDED");
        setStatus(terminated, "TERMINATED");
        exit(exited, "NORMAL");
        admin("/api/admin/interviews", "sort", "status,asc").andExpect(jsonPath("$.items[*].status").value(contains(
                "TERMINATED", "OVERTIME", "EXTENDED", "IN_INTERVIEW", "CHECKED_IN", "EXITED")));
        admin("/api/admin/interviews", "sort", "status,desc").andExpect(jsonPath("$.items[0].status").value("EXITED"));
        assertThat(checkedIn).isNotNull();
    }

    @Test
    void pagingIsBoundedAndTheTotalIsIndependentOfThePage() throws Exception {
        for (int i = 0; i < 7; i++) checkedInAt(in(ivy, roomA), "2026-03-10T10:0" + i + ":00Z");
        admin("/api/admin/interviews", "size", "3", "page", "0").andExpect(jsonPath("$.items", hasSize(3))).andExpect(jsonPath("$.total").value(7))
                .andExpect(jsonPath("$.size").value(3)).andExpect(jsonPath("$.items[0].checkedInAt").value("2026-03-10T10:06:00Z"));
        admin("/api/admin/interviews", "size", "3", "page", "2").andExpect(jsonPath("$.items", hasSize(1))).andExpect(jsonPath("$.items[0].checkedInAt").value("2026-03-10T10:00:00Z"));
        admin("/api/admin/interviews", "size", "3", "page", "9").andExpect(jsonPath("$.items", hasSize(0))).andExpect(jsonPath("$.total").value(7));
        admin("/api/admin/interviews", "page", "-4", "size", "3").andExpect(jsonPath("$.page").value(0)).andExpect(jsonPath("$.items", hasSize(3)));
        admin("/api/admin/interviews", "size", "0").andExpect(jsonPath("$.size").value(1));
        admin("/api/admin/interviews", "size", "5000").andExpect(jsonPath("$.size").value(100));
    }

    @Test
    void paginationIsStableWhenTheSortKeyTies() throws Exception {
        for (int i = 0; i < 5; i++) checkedInAt(in(ivy, roomA), "2026-03-10T10:00:00Z"); // identical keys
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int p = 0; p < 3; p++) {
            String body = admin("/api/admin/interviews", "size", "2", "page", String.valueOf(p)).andReturn().getResponse().getContentAsString();
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"id\":\"([0-9a-f-]{36})\"").matcher(body);
            while (m.find()) assertThat(seen.add(m.group(1))).as("no interview may appear on two pages").isTrue();
        }
        assertThat(seen).hasSize(5);
    }

    // ---- needs review ------------------------------------------------------------------------------------------------

    @Test
    void needsReviewListsEachReasonAndLeavesOrdinaryInterviewsOut() throws Exception {
        Interview ordinary = in(ivy, roomA), exitedFine = in(ivy, roomA), auto = in(ivy, roomA), forced = in(ivy, roomA), backdated = in(ivy, roomA),
                exhausted = in(ivy, roomA), failedMail = in(ivy, roomA), several = in(ivy, roomA);
        exit(exitedFine, "NORMAL");
        exit(auto, "AUTO_CLOSED");
        exit(forced, "ADMIN_FORCED");
        exit(backdated, "NORMAL");
        set(backdated, "exit_time_backdated", true);
        alert(exhausted, 1, "OPEN", true);
        email(failedMail, "FAILED", null);
        exit(several, "AUTO_CLOSED");
        set(several, "exit_time_backdated", true);
        alert(several, 1, "CLOSED", true);
        email(several, "FAILED", null);
        email(ordinary, "SENT", null);
        alert(ordinary, 1, "ACKNOWLEDGED", false);

        admin("/api/admin/interviews/needs-review").andExpect(jsonPath("$.total").value(6))
                .andExpect(jsonPath("$.items[*].card.id").value(containsInAnyOrder(auto.id().toString(), forced.id().toString(), backdated.id().toString(),
                        exhausted.id().toString(), failedMail.id().toString(), several.id().toString())))
                .andExpect(jsonPath("$.items[?(@.card.id=='" + auto.id() + "')].reasons[0]").value(contains("AUTO_CLOSED")))
                .andExpect(jsonPath("$.items[?(@.card.id=='" + forced.id() + "')].reasons[0]").value(contains("ADMIN_FORCED")))
                .andExpect(jsonPath("$.items[?(@.card.id=='" + backdated.id() + "')].reasons[0]").value(contains("BACKDATED_EXIT")))
                .andExpect(jsonPath("$.items[?(@.card.id=='" + exhausted.id() + "')].reasons[0]").value(contains("ALERT_EXHAUSTED")))
                .andExpect(jsonPath("$.items[?(@.card.id=='" + failedMail.id() + "')].reasons[0]").value(contains("EMAIL_FAILED")))
                .andExpect(jsonPath("$.items[?(@.card.id=='" + several.id() + "')].reasons[*]").value(
                        containsInAnyOrder("AUTO_CLOSED", "BACKDATED_EXIT", "ALERT_EXHAUSTED", "EMAIL_FAILED")));
    }

    @Test
    void aFailedEmailThatWasSentAgainNoLongerNeedsReview() throws Exception {
        Interview iv = in(ivy, roomA);
        UUID failed = email(iv, "FAILED", null);
        admin("/api/admin/interviews/needs-review").andExpect(jsonPath("$.total").value(1));
        email(iv, "SENT", failed);
        admin("/api/admin/interviews/needs-review").andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void needsReviewLooksBackAWeekByDefaultAndTheWindowCanBeWidenedUpToNinetyDays() throws Exception {
        Interview recent = in(ivy, roomA), old = in(ivy, roomA), ancient = in(ivy, roomA);
        for (Interview iv : new Interview[]{recent, old, ancient}) exit(iv, "AUTO_CLOSED");
        checkedInAt(old, Instant.now().minusSeconds(20L * 24 * 3600).toString());
        checkedInAt(ancient, Instant.now().minusSeconds(200L * 24 * 3600).toString());
        admin("/api/admin/interviews/needs-review").andExpect(jsonPath("$.total").value(1));
        admin("/api/admin/interviews/needs-review", "days", "30").andExpect(jsonPath("$.total").value(2));
        admin("/api/admin/interviews/needs-review", "days", "9999").andExpect(jsonPath("$.total").value(2)); // capped at 90 days
        admin("/api/admin/interviews/needs-review", "days", "0").andExpect(jsonPath("$.total").value(1));    // at least 1 day
    }

    @Test
    void needsReviewIsNewestFirstAndPaged() throws Exception {
        for (int i = 0; i < 4; i++) {
            Interview iv = in(ivy, roomA);
            exit(iv, "AUTO_CLOSED");
            checkedInAt(iv, Instant.now().minusSeconds(3600L * (4 - i)).toString());
        }
        admin("/api/admin/interviews/needs-review", "size", "3").andExpect(jsonPath("$.items", hasSize(3))).andExpect(jsonPath("$.total").value(4));
        admin("/api/admin/interviews/needs-review", "size", "3", "page", "1").andExpect(jsonPath("$.items", hasSize(1)));
        String first = admin("/api/admin/interviews/needs-review", "size", "1").andReturn().getResponse().getContentAsString();
        assertThat(first).contains("\"card\"").contains("\"reasons\"");
    }

    // ---- detail drawer -----------------------------------------------------------------------------------------------

    @Test
    void detailCarriesTheCardTheContactDetailsAndTheHistories() throws Exception {
        Interview iv = in(ivy, roomA);
        jdbc.sql("""
                UPDATE candidates SET id_proof_type = 'PASSPORT', id_proof_last4 = '4321', id_proof_number_enc = decode('deadbeef', 'hex')
                WHERE id = (SELECT candidate_id FROM interviews WHERE id = :id)""").param("id", iv.id()).update();
        UUID alertId = alert(iv, 1, "ACKNOWLEDGED", false);
        jdbc.sql("UPDATE overtime_alerts SET acknowledged_at = now(), acknowledged_by = :u, ack_method = 'DASHBOARD' WHERE id = :id").param("u", ivy.id()).param("id", alertId).update();
        jdbc.sql("""
                INSERT INTO interview_extensions (interview_id, extension_no, minutes, extended_by, extended_at, previous_deadline, new_deadline, alert_id)
                VALUES (:i, 1, 15, :g, now(), now(), now() + interval '15 minutes', :a)""").param("i", iv.id()).param("g", guard.id()).param("a", alertId).update();
        email(iv, "SENT", null);
        email(iv, "FAILED", null);
        set(iv, "exit_note", "closed by hand");

        admin("/api/admin/interviews/" + iv.id())
                .andExpect(jsonPath("$.card.id").value(iv.id().toString())).andExpect(jsonPath("$.card.candidateName").value(candidateOf(iv)))
                .andExpect(jsonPath("$.candidate.phone").value("9000000001")).andExpect(jsonPath("$.candidate.email").value("cand1@mail.test"))
                .andExpect(jsonPath("$.candidate.idProofType").value("PASSPORT")).andExpect(jsonPath("$.candidate.idProofLast4").value("4321"))
                .andExpect(jsonPath("$.candidate.purged").value(false))
                .andExpect(jsonPath("$.checkedInBy").value("Gary Guard")).andExpect(jsonPath("$.exitedBy").doesNotExist()).andExpect(jsonPath("$.exitNote").value("closed by hand"))
                .andExpect(jsonPath("$.extensions", hasSize(1))).andExpect(jsonPath("$.extensions[0].extensionNo").value(1))
                .andExpect(jsonPath("$.extensions[0].minutes").value(15)).andExpect(jsonPath("$.extensions[0].extendedBy").value("Gary Guard"))
                .andExpect(jsonPath("$.alerts", hasSize(1))).andExpect(jsonPath("$.alerts[0].status").value("ACKNOWLEDGED"))
                .andExpect(jsonPath("$.alerts[0].acknowledgedBy").value("Ivy Interviewer")).andExpect(jsonPath("$.alerts[0].ackMethod").value("DASHBOARD"))
                .andExpect(jsonPath("$.emails", hasSize(2))).andExpect(jsonPath("$.emails[*].status").value(containsInAnyOrder("SENT", "FAILED")))
                .andExpect(jsonPath("$.emails[0].to").value("ivy.iv@example.com"));
    }

    @Test
    void detailNeverContainsTheFullIdNumberOrItsCiphertext() throws Exception {
        Interview iv = in(ivy, roomA);
        jdbc.sql("UPDATE candidates SET id_proof_last4 = '4321', id_proof_number_enc = decode('deadbeef', 'hex') WHERE id = (SELECT candidate_id FROM interviews WHERE id = :id)")
                .param("id", iv.id()).update();
        String body = admin("/api/admin/interviews/" + iv.id()).andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("deadbeef").doesNotContain("idProofNumber");
    }

    @Test
    void detailOfAPurgedCandidateHasNoPersonalData() throws Exception {
        Interview iv = in(ivy, roomA);
        jdbc.sql("UPDATE candidates SET full_name = '', phone = NULL, email = NULL, id_proof_last4 = NULL, photo_key = NULL, purged_at = now() WHERE id = (SELECT candidate_id FROM interviews WHERE id = :id)")
                .param("id", iv.id()).update();
        admin("/api/admin/interviews/" + iv.id()).andExpect(jsonPath("$.card.candidateName").value("Purged")).andExpect(jsonPath("$.card.photoUrl").doesNotExist())
                .andExpect(jsonPath("$.candidate.purged").value(true)).andExpect(jsonPath("$.candidate.phone").doesNotExist())
                .andExpect(jsonPath("$.candidate.email").doesNotExist());
    }

    @Test
    void detailOfAnExitedInterviewNamesWhoClosedIt() throws Exception {
        Interview iv = in(ivy, roomA);
        jdbc.sql("UPDATE interviews SET status = 'EXITED', exited_at = now(), exit_type = 'NORMAL', exited_by = :u WHERE id = :id").param("u", guard.id()).param("id", iv.id()).update();
        admin("/api/admin/interviews/" + iv.id()).andExpect(jsonPath("$.exitedBy").value("Gary Guard")).andExpect(jsonPath("$.card.status").value("EXITED"))
                .andExpect(jsonPath("$.extensions", hasSize(0))).andExpect(jsonPath("$.alerts", hasSize(0))).andExpect(jsonPath("$.emails", hasSize(0)));
    }

    @Test
    void anUnknownInterviewIs404() throws Exception {
        getAs(admin, "/api/admin/interviews/" + UUID.randomUUID()).andExpect(status().isNotFound());
    }
}
