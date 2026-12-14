package com.coditas.visitortracker.report;

import static org.hamcrest.Matchers.closeTo;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.equalToIgnoringCase;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

/** Module 09 report endpoints against the real database, checked against the hand-calculated golden dataset. */
class ReportControllerTest extends ReportTestBase {
    private static final String[] ENDPOINTS = {"summary", "by-interviewer", "by-room", "by-position", "by-day", "response-times"};

    private ResultActions report(String name, String... filters) throws Exception {
        return getAs(admin, "/api/admin/reports/" + name, concat(DAY, filters)).andExpect(status().isOk());
    }

    // ---- who may call ------------------------------------------------------------------------------------------------

    @Test
    void onlyAdminsMayReadReports() throws Exception {
        seedGolden();
        for (String e : ENDPOINTS) {
            String path = "/api/admin/reports/" + e;
            getAs(guard, path, DAY).andExpect(status().isForbidden());
            getAs(ivy, path, DAY).andExpect(status().isForbidden());
            mvc.perform(get(path).param("from", "2026-03-10").param("to", "2026-03-10")).andExpect(status().isUnauthorized());
            getAs(admin, path, DAY).andExpect(status().isOk());
        }
        getAs(guard, "/api/admin/exports/interviews", DAY).andExpect(status().isForbidden());
        getAs(ivy, "/api/admin/exports/interviews", DAY).andExpect(status().isForbidden());
    }

    // ---- the golden dataset --------------------------------------------------------------------------------------------

    @Test
    void summaryMatchesTheHandCalculatedNumbers() throws Exception {
        seedGolden();
        report("summary")
                .andExpect(jsonPath("$.range.from").value("2026-03-10")).andExpect(jsonPath("$.range.to").value("2026-03-10"))
                .andExpect(jsonPath("$.range.timeZone").value("Asia/Kolkata")).andExpect(jsonPath("$.range.days").value(1))
                .andExpect(jsonPath("$.stats.interviews").value(10))      // the 00:30 interview of 11 March (= 10 March in UTC) is not in
                .andExpect(jsonPath("$.stats.open").value(1))
                .andExpect(jsonPath("$.stats.exited").value(9))
                .andExpect(jsonPath("$.stats.normalExits").value(6))      // #1 #2 #3 #4 #5 #9b
                .andExpect(jsonPath("$.stats.excluded").value(3))         // auto-closed, admin-forced, back-dated
                .andExpect(jsonPath("$.stats.avgDurationSeconds").value(closeTo(2600.0, 0.001)))     // (30+50+60+20+70+30)/6 = 43.33 min
                .andExpect(jsonPath("$.stats.medianDurationSeconds").value(closeTo(2400.0, 0.001)))  // 20 30 30 50 60 70 -> 40 min
                .andExpect(jsonPath("$.stats.p90DurationSeconds").value(closeTo(3900.0, 0.001)))     // 4.5th of 0..5 -> 65 min
                .andExpect(jsonPath("$.stats.overtime").value(4)).andExpect(jsonPath("$.stats.overtimePct").value(40.0))
                .andExpect(jsonPath("$.stats.terminated").value(2)).andExpect(jsonPath("$.stats.terminatedPct").value(20.0))
                .andExpect(jsonPath("$.stats.alerts").value(5)).andExpect(jsonPath("$.stats.acknowledged").value(3))
                .andExpect(jsonPath("$.stats.unanswered").value(2)).andExpect(jsonPath("$.stats.escalations").value(2))
                .andExpect(jsonPath("$.stats.avgAckSeconds").value(closeTo(340.0, 0.001)))           // (120+300+600)/3
                .andExpect(jsonPath("$.extensionUsage[0].extensions").value(0)).andExpect(jsonPath("$.extensionUsage[0].interviews").value(6))
                .andExpect(jsonPath("$.extensionUsage[1].interviews").value(2)).andExpect(jsonPath("$.extensionUsage[2].interviews").value(2))
                .andExpect(jsonPath("$.peakHours", hasSize(24)))
                .andExpect(jsonPath("$.peakHours[0]").value(1))           // 00:10
                .andExpect(jsonPath("$.peakHours[9]").value(1)).andExpect(jsonPath("$.peakHours[10]").value(1)).andExpect(jsonPath("$.peakHours[11]").value(1))
                .andExpect(jsonPath("$.peakHours[12]").value(1)).andExpect(jsonPath("$.peakHours[14]").value(1)).andExpect(jsonPath("$.peakHours[15]").value(1))
                .andExpect(jsonPath("$.peakHours[16]").value(2)).andExpect(jsonPath("$.peakHours[18]").value(1)).andExpect(jsonPath("$.peakHours[13]").value(0));
    }

    @Test
    void averageDurationExcludesAutoClosedForcedAndBackdatedExitsAndSaysHowManyWereLeftOut() throws Exception {
        seedGolden();
        // if the three excluded exits (8 h, 60 min, 30 min) were counted the average would be far from 43.3 min
        report("summary").andExpect(jsonPath("$.stats.excluded").value(3)).andExpect(jsonPath("$.stats.normalExits").value(6))
                .andExpect(jsonPath("$.stats.avgDurationSeconds").value(closeTo(2600.0, 0.001)));
    }

    @Test
    void breakdownsAddUpAndMatchTheGoldenNumbers() throws Exception {
        seedGolden();
        report("by-interviewer").andExpect(jsonPath("$.dimension").value("interviewer")).andExpect(jsonPath("$.rows", hasSize(2)))
                .andExpect(jsonPath("$.rows[0].label").value("Ivy Interviewer")).andExpect(jsonPath("$.rows[0].id").value(ivy.id().toString()))
                .andExpect(jsonPath("$.rows[0].stats.interviews").value(6)).andExpect(jsonPath("$.rows[0].stats.normalExits").value(4))
                .andExpect(jsonPath("$.rows[0].stats.excluded").value(1)).andExpect(jsonPath("$.rows[0].stats.open").value(1))
                .andExpect(jsonPath("$.rows[0].stats.avgDurationSeconds").value(closeTo(2550.0, 0.001)))   // 30 50 60 30 -> 42.5 min
                .andExpect(jsonPath("$.rows[0].stats.overtime").value(2)).andExpect(jsonPath("$.rows[0].stats.terminated").value(1))
                .andExpect(jsonPath("$.rows[0].stats.avgAckSeconds").value(closeTo(210.0, 0.001)))        // 120, 300
                .andExpect(jsonPath("$.rows[1].label").value("Oscar Other")).andExpect(jsonPath("$.rows[1].stats.interviews").value(4))
                .andExpect(jsonPath("$.rows[1].stats.avgDurationSeconds").value(closeTo(2700.0, 0.001)))   // 20 70 -> 45 min
                .andExpect(jsonPath("$.rows[1].stats.unanswered").value(2)).andExpect(jsonPath("$.rows[1].stats.avgAckSeconds").value(closeTo(600.0, 0.001)));

        report("by-room").andExpect(jsonPath("$.rows", hasSize(2)))
                .andExpect(jsonPath("$.rows[0].label").value("Room A")).andExpect(jsonPath("$.rows[0].stats.interviews").value(6))
                .andExpect(jsonPath("$.rows[0].stats.normalExits").value(4))     // 30 50 20 30 (the back-dated and forced ones are out) = 32.5 min
                .andExpect(jsonPath("$.rows[0].stats.avgDurationSeconds").value(closeTo(1950.0, 0.001)))
                .andExpect(jsonPath("$.rows[1].label").value("Room B")).andExpect(jsonPath("$.rows[1].stats.interviews").value(4));

        // positions are free text: "Java Dev" and "java dev" are one row
        report("by-position").andExpect(jsonPath("$.rows", hasSize(3)))
                .andExpect(jsonPath("$.rows[0].label", equalToIgnoringCase("java dev"))).andExpect(jsonPath("$.rows[0].stats.interviews").value(4))
                .andExpect(jsonPath("$.rows[1].label").value("QA")).andExpect(jsonPath("$.rows[1].stats.interviews").value(4))
                .andExpect(jsonPath("$.rows[2].label").value("Designer")).andExpect(jsonPath("$.rows[2].stats.interviews").value(2))
                .andExpect(jsonPath("$.rows[0].id").doesNotExist());
    }

    @Test
    void byDayHasOnePointPerCompanyDayAndFillsEmptyDays() throws Exception {
        seedGolden();
        getAs(admin, "/api/admin/reports/by-day", "from", "2026-03-09", "to", "2026-03-12").andExpect(status().isOk())
                .andExpect(jsonPath("$.points", hasSize(4)))
                .andExpect(jsonPath("$.points[*].date", contains("2026-03-09", "2026-03-10", "2026-03-11", "2026-03-12")))
                .andExpect(jsonPath("$.points[0].stats.interviews").value(0)).andExpect(jsonPath("$.points[0].stats.avgDurationSeconds").doesNotExist())
                .andExpect(jsonPath("$.points[1].stats.interviews").value(10)).andExpect(jsonPath("$.points[1].stats.overtime").value(4))
                .andExpect(jsonPath("$.points[2].stats.interviews").value(1)).andExpect(jsonPath("$.points[2].stats.avgDurationSeconds").value(closeTo(1200.0, 0.001)))
                .andExpect(jsonPath("$.points[3].stats.interviews").value(0));
    }

    @Test
    void responseTimesCountAcknowledgementsByMethod() throws Exception {
        seedGolden();
        report("response-times").andExpect(jsonPath("$.alerts").value(5)).andExpect(jsonPath("$.acknowledged").value(3))
                .andExpect(jsonPath("$.unanswered").value(2)).andExpect(jsonPath("$.escalations").value(2))
                .andExpect(jsonPath("$.avgSeconds").value(closeTo(340.0, 0.001))).andExpect(jsonPath("$.medianSeconds").value(closeTo(300.0, 0.001)))
                .andExpect(jsonPath("$.p90Seconds").value(closeTo(540.0, 0.001)))   // 0.9 * 2 = 1.8 -> 300 + 0.8 * 300
                .andExpect(jsonPath("$.byEmailLink").value(1)).andExpect(jsonPath("$.byDashboard").value(1)).andExpect(jsonPath("$.byAdminOnBehalf").value(1));
    }

    // ---- time zones ----------------------------------------------------------------------------------------------------

    @Test
    void rangeBoundariesAreCompanyMidnightsNotUtcMidnights() throws Exception {
        seedGolden();
        // 11 March 00:30 IST is 10 March 19:00 UTC: it belongs to the 11th for a company in Kolkata
        getAs(admin, "/api/admin/reports/summary", "from", "2026-03-11", "to", "2026-03-11").andExpect(status().isOk())
                .andExpect(jsonPath("$.stats.interviews").value(1));
        getAs(admin, "/api/admin/reports/summary", "from", "2026-03-10", "to", "2026-03-11").andExpect(status().isOk())
                .andExpect(jsonPath("$.stats.interviews").value(11)).andExpect(jsonPath("$.range.days").value(2));
        putSetting("company_timezone", "UTC");   // the same data in UTC: 00:10 IST of the 10th is the 9th, 00:30 IST of the 11th is the 10th
        report("summary").andExpect(jsonPath("$.stats.interviews").value(10)).andExpect(jsonPath("$.range.timeZone").value("UTC"));
        getAs(admin, "/api/admin/reports/summary", "from", "2026-03-09", "to", "2026-03-09").andExpect(status().isOk())
                .andExpect(jsonPath("$.stats.interviews").value(1));
    }

    @Test
    void aDayWithADaylightSavingShiftStillCoversItsWholeLength() throws Exception {
        putSetting("company_timezone", "Europe/Berlin"); // 29 March 2026: clocks go forward, the day has 23 hours
        seed("Early", ivy, roomA, "Dev", "2026-03-29 00:05+01:00", "2026-03-29 00:35+01:00", "NORMAL", false, null, null, 0, "EXITED");
        seed("Late", ivy, roomA, "Dev", "2026-03-29 23:55+02:00", "2026-03-30 00:20+02:00", "NORMAL", false, null, null, 0, "EXITED");
        seed("Next", ivy, roomA, "Dev", "2026-03-30 00:01+02:00", "2026-03-30 00:30+02:00", "NORMAL", false, null, null, 0, "EXITED");
        getAs(admin, "/api/admin/reports/summary", "from", "2026-03-29", "to", "2026-03-29").andExpect(status().isOk()).andExpect(jsonPath("$.stats.interviews").value(2));
        getAs(admin, "/api/admin/reports/by-day", "from", "2026-03-29", "to", "2026-03-30").andExpect(status().isOk())
                .andExpect(jsonPath("$.points[0].stats.interviews").value(2)).andExpect(jsonPath("$.points[1].stats.interviews").value(1));
    }

    // ---- no data, filters ----------------------------------------------------------------------------------------------

    @Test
    void noDataGivesNullsNotZeroMinutes() throws Exception {
        getAs(admin, "/api/admin/reports/summary", "from", "2026-01-01", "to", "2026-01-07").andExpect(status().isOk())
                .andExpect(jsonPath("$.stats.interviews").value(0)).andExpect(jsonPath("$.stats.avgDurationSeconds").doesNotExist())
                .andExpect(jsonPath("$.stats.medianDurationSeconds").doesNotExist()).andExpect(jsonPath("$.stats.overtimePct").doesNotExist())
                .andExpect(jsonPath("$.stats.avgAckSeconds").doesNotExist()).andExpect(jsonPath("$.peakHours", hasSize(24)));
        getAs(admin, "/api/admin/reports/response-times", "from", "2026-01-01", "to", "2026-01-07").andExpect(status().isOk())
                .andExpect(jsonPath("$.alerts").value(0)).andExpect(jsonPath("$.avgSeconds").doesNotExist());
        getAs(admin, "/api/admin/reports/by-interviewer", "from", "2026-01-01", "to", "2026-01-07").andExpect(status().isOk()).andExpect(jsonPath("$.rows", hasSize(0)));
    }

    @Test
    void everyFilterNarrowsEveryReport() throws Exception {
        seedGolden();
        report("summary", "interviewerId", ivy.id().toString()).andExpect(jsonPath("$.stats.interviews").value(6));
        report("summary", "roomId", roomB.toString()).andExpect(jsonPath("$.stats.interviews").value(4));
        report("summary", "status", "EXITED").andExpect(jsonPath("$.stats.interviews").value(9));
        report("summary", "status", "checked_in,exited").andExpect(jsonPath("$.stats.interviews").value(10));
        report("summary", "position", "qa").andExpect(jsonPath("$.stats.interviews").value(4));           // case-insensitive, substring
        report("summary", "position", "java", "interviewerId", ivy.id().toString()).andExpect(jsonPath("$.stats.interviews").value(2));
        report("summary", "position", "%").andExpect(jsonPath("$.stats.interviews").value(0));             // a typed % is a literal character
        report("by-room", "interviewerId", oscar.id().toString()).andExpect(jsonPath("$.rows[0].stats.interviews").value(2));
        report("response-times", "interviewerId", ivy.id().toString()).andExpect(jsonPath("$.alerts").value(2));
        report("by-day", "roomId", roomA.toString()).andExpect(jsonPath("$.points[0].stats.interviews").value(6));
    }

    @Test
    void reportsOnPurgedCandidatesStillCountThem() throws Exception {
        seedGolden();
        jdbc.sql("UPDATE candidates SET full_name = '', phone = NULL, email = NULL, purged_at = now()").update();
        report("summary").andExpect(jsonPath("$.stats.interviews").value(10)).andExpect(jsonPath("$.stats.avgDurationSeconds").value(closeTo(2600.0, 0.001)));
        report("by-interviewer").andExpect(jsonPath("$.rows[0].stats.interviews").value(6));
    }

    // ---- validation ----------------------------------------------------------------------------------------------------

    @Test
    void theRangeIsRequiredOrderedAndAtMost366Days() throws Exception {
        for (String e : ENDPOINTS) {
            String path = "/api/admin/reports/" + e;
            getAs(admin, path).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("RANGE_REQUIRED"));
            getAs(admin, path, "from", "2026-03-10").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("RANGE_REQUIRED"));
            getAs(admin, path, "from", "2026-03-10", "to", "2026-03-09").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("BAD_RANGE"));
            getAs(admin, path, "from", "2025-01-01", "to", "2026-01-02").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("RANGE_TOO_LONG")); // 367 days
        }
        getAs(admin, "/api/admin/reports/summary", "from", "2025-01-01", "to", "2026-01-01").andExpect(status().isOk()); // 366 days
        getAs(admin, "/api/admin/reports/summary", "from", "2026-02-30", "to", "2026-03-01").andExpect(status().isBadRequest());
        getAs(admin, "/api/admin/reports/summary", "from", "2026-03-10", "to", "2026-03-10", "status", "NOPE").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_STATUS"));
        getAs(admin, "/api/admin/reports/summary", "from", "2026-03-10", "to", "2026-03-10", "interviewerId", "not-a-uuid").andExpect(status().isBadRequest());
        assert LocalDate.parse("2025-01-01").plusDays(365).equals(LocalDate.parse("2026-01-01"));
    }

    @Test
    void reportsAreNeverCached() throws Exception {
        getAs(admin, "/api/admin/reports/summary", DAY).andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));
    }
}
