package com.coditas.visitortracker.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.coditas.visitortracker.interview.Interview;
import com.coditas.visitortracker.support.IntegrationTestBase;
import com.coditas.visitortracker.user.Role;
import com.coditas.visitortracker.user.UserRow;
import java.io.StringReader;
import java.util.List;
import java.util.UUID;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

class AuditControllerTest extends IntegrationTestBase {
    @Autowired MockMvc mvc;
    @Autowired AuditService auditService;
    @Autowired TransactionTemplate tx;
    UserRow admin, guard, interviewer;

    @BeforeEach
    void setUp() {
        admin = createUser(Role.ADMIN, "Ada Admin", "ada.min@example.com");
        guard = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com");
        interviewer = createUser(Role.INTERVIEWER, "Ivy Interviewer", "ivy.iv@example.com");
    }

    private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, UserRow u) { return b.with(authentication(authToken(u))).with(csrf()); }

    /** Writes an audit row with an explicit timestamp (the table is append-only, so tests can only insert). */
    private void row(String at, UserRow actor, String label, String action, UUID interviewId, String details) {
        jdbc.sql("""
                INSERT INTO audit_log (occurred_at, actor_type, actor_user_id, actor_role, actor_label, action, entity_type, entity_id, interview_id, details, ip)
                VALUES (CAST(:at AS timestamptz), 'USER', :u, :r, :l, :a, 'x', 'e1', :iv, CAST(:d AS jsonb), '10.0.0.1')
                """).param("at", at).param("u", actor == null ? null : actor.id()).param("r", actor == null ? null : actor.role().name())
                .param("l", label).param("a", action).param("iv", interviewId).param("d", details).update();
    }

    // ---- search ------------------------------------------------------------------------------------------------------

    @Test
    void fromAndToAreWholeDaysInTheCompanyTimezoneInclusive() throws Exception {
        // company timezone Asia/Kolkata = UTC+5:30: the 10th runs from 2026-03-09T18:30Z to 2026-03-10T18:30Z
        row("2026-03-09T18:29:59Z", guard, "Gary", "LOGIN_SUCCESS", null, null);   // 23:59:59 IST on the 9th
        row("2026-03-09T18:30:00Z", guard, "Gary", "LOGIN_SUCCESS", null, null);   // 00:00:00 IST on the 10th
        row("2026-03-10T18:29:59Z", guard, "Gary", "LOGIN_SUCCESS", null, null);   // 23:59:59 IST on the 10th
        row("2026-03-10T18:30:00Z", guard, "Gary", "LOGIN_SUCCESS", null, null);   // 00:00:00 IST on the 11th

        search("from", "2026-03-10", "to", "2026-03-10").andExpect(jsonPath("$.total").value(2));
        search("from", "2026-03-10").andExpect(jsonPath("$.total").value(3));
        search("to", "2026-03-10").andExpect(jsonPath("$.total").value(3));
        search("from", "2026-03-11", "to", "2026-03-11").andExpect(jsonPath("$.total").value(1));
        search("from", "2026-03-12").andExpect(jsonPath("$.total").value(0));

        putSetting("company_timezone", "UTC");
        search("from", "2026-03-10", "to", "2026-03-10").andExpect(jsonPath("$.total").value(2)) // 18:29:59Z and 18:30:00Z (the 9th's rows are out)
                .andExpect(jsonPath("$.items[0].occurredAt").value("2026-03-10T18:30:00Z"));
    }

    @Test
    void actorFilterAndNewestFirstOrdering() throws Exception {
        row("2026-03-10T10:00:00Z", guard, "Gary", "LOGIN_SUCCESS", null, null);
        row("2026-03-10T11:00:00Z", interviewer, "Ivy", "LOGIN_SUCCESS", null, null);
        row("2026-03-10T12:00:00Z", guard, "Gary", "LOGOUT", null, null);
        search("actorId", guard.id().toString()).andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].action").value("LOGOUT")).andExpect(jsonPath("$.items[1].action").value("LOGIN_SUCCESS"))
                .andExpect(jsonPath("$.items[0].actor").value("Gary")).andExpect(jsonPath("$.items[0].actorRole").value("GUARD"));
        search("actorId", UUID.randomUUID().toString()).andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void actionFilterTakesACommaSeparatedListAndIgnoresBlanks() throws Exception {
        row("2026-03-10T10:00:00Z", guard, "Gary", "LOGIN_SUCCESS", null, null);
        row("2026-03-10T10:01:00Z", guard, "Gary", "LOGIN_FAILED", null, null);
        row("2026-03-10T10:02:00Z", guard, "Gary", "ACCOUNT_LOCKED", null, null);
        row("2026-03-10T10:03:00Z", guard, "Gary", "LOGOUT", null, null);
        search("action", "LOGIN_FAILED").andExpect(jsonPath("$.total").value(1));
        search("action", "LOGIN_FAILED,ACCOUNT_LOCKED").andExpect(jsonPath("$.total").value(2));
        search("action", "LOGIN_FAILED, ACCOUNT_LOCKED ,LOGOUT").andExpect(jsonPath("$.total").value(3)); // spaces around the commas are tolerated
        search("action", "NOPE").andExpect(jsonPath("$.total").value(0));
        search("action", "").andExpect(jsonPath("$.total").value(4));
        search("action", "   ").andExpect(jsonPath("$.total").value(4));
        search("action", ",").andExpect(jsonPath("$.total").value(4));          // only separators: no filter (used to be a SQL error)
        search("action", ", LOGOUT,,").andExpect(jsonPath("$.total").value(1));
    }

    @Test
    void interviewAndRefFilters() throws Exception {
        Interview a = checkIn(guard, interviewer, createRoom("Room 1A"), 60), b = checkIn(guard, interviewer, createRoom("Room 1B"), 60);
        // each check-in wrote one CHECKED_IN entry linked to its interview
        search("interviewId", a.id().toString()).andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].interviewRef").value(a.publicRef()))
                .andExpect(jsonPath("$.items[0].interviewId").value(a.id().toString()));
        search("ref", b.publicRef()).andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].interviewId").value(b.id().toString()));
        search("ref", "-0001").andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].interviewRef").value(a.publicRef()));
        search("ref", a.publicRef().toLowerCase()).andExpect(jsonPath("$.total").value(1)); // ILIKE
        search("ref", "IV-").andExpect(jsonPath("$.total").value(2));
        search("ref", "ZZZ").andExpect(jsonPath("$.total").value(0));
        search("interviewId", UUID.randomUUID().toString()).andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void combinedFiltersAreAnded() throws Exception {
        row("2026-03-10T10:00:00Z", guard, "Gary", "LOGIN_FAILED", null, null);
        row("2026-03-10T10:00:00Z", interviewer, "Ivy", "LOGIN_FAILED", null, null);
        row("2026-03-12T10:00:00Z", guard, "Gary", "LOGIN_FAILED", null, null);
        search("actorId", guard.id().toString(), "action", "LOGIN_FAILED", "from", "2026-03-10", "to", "2026-03-10").andExpect(jsonPath("$.total").value(1));
    }

    @Test
    void pagingIsBoundedAndTotalIsIndependentOfThePage() throws Exception {
        for (int i = 0; i < 7; i++) row("2026-03-10T10:0" + i + ":00Z", guard, "Gary", "LOGIN_SUCCESS", null, null);
        search("size", "3", "page", "0").andExpect(jsonPath("$.items.length()").value(3)).andExpect(jsonPath("$.total").value(7)).andExpect(jsonPath("$.size").value(3))
                .andExpect(jsonPath("$.items[0].occurredAt").value("2026-03-10T10:06:00Z"));
        search("size", "3", "page", "2").andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.items[0].occurredAt").value("2026-03-10T10:00:00Z"));
        search("size", "3", "page", "9").andExpect(jsonPath("$.items.length()").value(0)).andExpect(jsonPath("$.total").value(7));
        search("size", "3", "page", "-4").andExpect(jsonPath("$.items[0].occurredAt").value("2026-03-10T10:06:00Z"));
        search("size", "0").andExpect(jsonPath("$.size").value(1)).andExpect(jsonPath("$.items.length()").value(1));
        search("size", "-9").andExpect(jsonPath("$.size").value(1));
        search("size", "5000").andExpect(jsonPath("$.size").value(200));
        search().andExpect(jsonPath("$.size").value(50));
    }

    @Test
    void searchItemsCarryDetailsAndIp() throws Exception {
        row("2026-03-10T10:00:00Z", guard, "Gary", "EXTENDED", null, "{\"extensionNo\": 1}");
        search().andExpect(jsonPath("$.items[0].ip").value("10.0.0.1")).andExpect(jsonPath("$.items[0].details").value(org.hamcrest.Matchers.containsString("extensionNo")))
                .andExpect(jsonPath("$.items[0].entityType").value("x"));
    }

    @Test
    void onlyAdminsMaySearchOrExport() throws Exception {
        for (UserRow u : new UserRow[]{guard, interviewer}) {
            mvc.perform(as(get("/api/admin/audit"), u)).andExpect(status().isForbidden());
            mvc.perform(as(get("/api/admin/audit/export"), u)).andExpect(status().isForbidden());
        }
        mvc.perform(get("/api/admin/audit")).andExpect(status().isUnauthorized());
        assertThat(auditCount(AuditAction.EXPORT_CREATED)).isZero();
    }

    // ---- export --------------------------------------------------------------------------------------------------

    private List<CSVRecord> parse(String csvWithBom) throws Exception {
        assertThat(csvWithBom).startsWith("﻿");
        return CSVFormat.DEFAULT.parse(new StringReader(csvWithBom.substring(1))).getRecords();
    }

    @Test
    void exportNeutralisesFormulaInjectionInEveryTextColumn() throws Exception {
        row("2026-03-10T10:00:00Z", guard, "=HYPERLINK(\"http://evil\",\"click\")", "LOGIN_SUCCESS", null, null);
        row("2026-03-10T10:01:00Z", guard, "+SUM(1,1)", "LOGIN_SUCCESS", null, null);
        row("2026-03-10T10:02:00Z", guard, "-2+3", "LOGIN_SUCCESS", null, null);
        row("2026-03-10T10:03:00Z", guard, "@cmd", "LOGIN_SUCCESS", null, null);
        row("2026-03-10T10:04:00Z", guard, "\tTABBED", "LOGIN_SUCCESS", null, null);
        row("2026-03-10T10:05:00Z", guard, "Normal, with comma and \"quotes\"", "LOGIN_SUCCESS", null, "{\"note\": \"=1+1\"}");

        String body = mvc.perform(as(get("/api/admin/audit/export"), admin)).andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/csv; charset=UTF-8"))
                .andExpect(header().string("Content-Disposition", "attachment; filename=audit-log.csv"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse().getContentAsString();
        List<CSVRecord> records = parse(body);
        assertThat(records.get(0).toList()).containsExactly("occurred_at", "actor", "role", "action", "entity_type", "entity_id", "interview_ref", "details", "ip");
        List<String> actors = records.stream().skip(1).map(r -> r.get(1)).toList();
        assertThat(actors).contains("'=HYPERLINK(\"http://evil\",\"click\")", "'+SUM(1,1)", "'-2+3", "'@cmd", "'\tTABBED", "Normal, with comma and \"quotes\"");
        for (CSVRecord r : records.subList(1, records.size()))
            for (String cell : r) assertThat(cell).as("no cell may start a formula").doesNotStartWith("=").doesNotStartWith("+").doesNotStartWith("@").doesNotStartWith("\t");
        // timestamps are ISO instants, details stay JSON
        assertThat(records.get(1).get(0)).startsWith("2026-03-10T10:05:00");
    }

    @Test
    void exportAppliesTheSameFiltersAndWritesAnExportCreatedAuditEntry() throws Exception {
        row("2026-03-10T10:00:00Z", guard, "Gary", "LOGIN_FAILED", null, null);
        row("2026-03-10T10:01:00Z", guard, "Gary", "LOGOUT", null, null);
        row("2026-03-12T10:01:00Z", guard, "Gary", "LOGIN_FAILED", null, null);

        String body = mvc.perform(as(get("/api/admin/audit/export").param("action", "LOGIN_FAILED").param("from", "2026-03-10").param("to", "2026-03-10"), admin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<CSVRecord> records = parse(body);
        assertThat(records).hasSize(2); // header + 1 row
        assertThat(records.get(1).get(3)).isEqualTo("LOGIN_FAILED");

        assertThat(audit(AuditAction.EXPORT_CREATED)).hasSize(1);
        assertThat(audit(AuditAction.EXPORT_CREATED).get(0)).containsEntry("actor_user_id", admin.id()).containsEntry("entity_type", "audit_log");
        assertThat(audit(AuditAction.EXPORT_CREATED).get(0).get("details").toString()).contains("\"rows\": 1").contains("\"kind\": \"audit\"");
    }

    @Test
    void anEmptyExportIsStillAValidCsvAndStillAudited() throws Exception {
        String body = mvc.perform(as(get("/api/admin/audit/export").param("action", "NOPE"), admin)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(parse(body)).hasSize(1);
        assertThat(auditCount(AuditAction.EXPORT_CREATED)).isEqualTo(1);
    }

    // ---- append-only -----------------------------------------------------------------------------------------------

    @Test
    void theAuditTableRefusesUpdateAndDelete() {
        row("2026-03-10T10:00:00Z", guard, "Gary", "LOGIN_SUCCESS", null, null);
        assertThatThrownBy(() -> jdbc.sql("UPDATE audit_log SET action = 'TAMPERED'").update())
                .isInstanceOf(DataAccessException.class).hasMessageContaining("audit_log is append-only");
        assertThatThrownBy(() -> jdbc.sql("UPDATE audit_log SET actor_label = 'someone else' WHERE action = 'LOGIN_SUCCESS'").update())
                .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM audit_log").update())
                .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM audit_log WHERE action = 'LOGIN_SUCCESS'").update()).isInstanceOf(DataAccessException.class);
        assertThat(count("SELECT count(*) FROM audit_log WHERE action='LOGIN_SUCCESS' AND actor_label='Gary'")).isEqualTo(1);
    }

    @Test
    void onlyTheRetentionFlagAllowsDeletesAndNeverUpdates() {
        row("2026-03-10T10:00:00Z", guard, "Gary", "LOGIN_SUCCESS", null, null);
        row("2026-03-10T10:01:00Z", guard, "Gary", "LOGOUT", null, null);
        tx.executeWithoutResult(s -> {
            jdbc.sql("SELECT set_config('app.audit_purge', 'on', true)").query().listOfRows();
            assertThatThrownBy(() -> jdbc.sql("UPDATE audit_log SET action = 'X'").update()).isInstanceOf(DataAccessException.class);
        });
        assertThat(count("SELECT count(*) FROM audit_log")).isEqualTo(2);
        tx.executeWithoutResult(s -> {
            jdbc.sql("SELECT set_config('app.audit_purge', 'on', true)").query().listOfRows();
            assertThat(jdbc.sql("DELETE FROM audit_log WHERE action = 'LOGOUT'").update()).isEqualTo(1);
        });
        assertThat(count("SELECT count(*) FROM audit_log")).isEqualTo(1);
        // the flag was transaction-local: a later plain delete is blocked again
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM audit_log").update()).isInstanceOf(DataAccessException.class);
    }

    @Test
    void anAuditEntryJoinsTheCallersTransaction() {
        try {
            tx.executeWithoutResult(s -> {
                auditService.record(AuditAction.USER_CREATED, Actor.system("Test"), "user", "u1", null, java.util.Map.of("a", 1));
                throw new IllegalStateException("business failure");
            });
        } catch (IllegalStateException expected) { /* rolled back */ }
        assertThat(auditCount(AuditAction.USER_CREATED)).as("no audit entry for a rolled-back change").isZero();
        tx.executeWithoutResult(s -> auditService.record(AuditAction.USER_CREATED, Actor.system("Test"), "user", "u1", null, java.util.Map.of("a", 1)));
        assertThat(auditCount(AuditAction.USER_CREATED)).isEqualTo(1);
    }

    private org.springframework.test.web.servlet.ResultActions search(String... kv) throws Exception {
        MockHttpServletRequestBuilder b = as(get("/api/admin/audit"), admin);
        for (int i = 0; i < kv.length; i += 2) b.param(kv[i], kv[i + 1]);
        return mvc.perform(b).andExpect(status().isOk());
    }
}
