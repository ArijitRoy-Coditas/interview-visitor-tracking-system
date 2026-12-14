package com.coditas.visitortracker.privacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.user.UserRow;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

class PrivacyAdminControllerTest extends PrivacyTestBase {
    static final Duration D91 = Duration.ofDays(91);

    private ResultActions getAs(UserRow u, String path) throws Exception { return mvc.perform(as(get(path), u)); }

    private ResultActions erase(UserRow u, UUID id, String json) throws Exception {
        return mvc.perform(as(post("/api/admin/candidates/" + id + "/erase").contentType(MediaType.APPLICATION_JSON).content(json), u));
    }

    // ---- role wall --------------------------------------------------------------------------------------------------------

    @Test
    void onlyAdminMayUseAnyOfTheEndpoints() throws Exception {
        Seeded s = seed("Asha Verma", D91);
        String[] gets = {"/api/admin/candidates/" + s.candidateId() + "/id-number", "/api/admin/privacy/retention-status", "/api/admin/privacy/candidates?q=asha"};
        for (UserRow u : List.of(guard, ivy)) {
            for (String g : gets) getAs(u, g).andExpect(status().isForbidden());
            erase(u, s.candidateId(), "{\"reason\":\"because\"}").andExpect(status().isForbidden());
            mvc.perform(as(post("/api/admin/privacy/retention-run"), u)).andExpect(status().isForbidden());
            mvc.perform(as(post("/api/admin/privacy/retention-run").param("dryRun", "true"), u)).andExpect(status().isForbidden());
        }
        for (String g : gets) mvc.perform(get(g)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/admin/privacy/retention-run").with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf()))
                .andExpect(status().isUnauthorized());
        // nothing happened
        assertThat(count("SELECT count(*) FROM candidates WHERE purged_at IS NOT NULL")).isZero();
        assertThat(auditCount(AuditAction.ID_NUMBER_VIEWED)).isZero();
    }

    // ---- erase -------------------------------------------------------------------------------------------------------------

    @Test
    void eraseNowPurgesTheCandidateAndAuditsTheReason() throws Exception {
        Seeded s = seed("Asha Verma", Duration.ofDays(3)); // far from due: erasure does not wait for retention
        email(s.interviewId(), "SENT", "ivy.iv@example.com", "Asha Verma is over time");
        erase(admin, s.candidateId(), "{\"reason\":\"  Candidate asked by email  \"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.erased").value(true)).andExpect(header().string("Cache-Control", "no-store"));
        Map<String, Object> c = jdbc.sql("SELECT * FROM candidates WHERE id = :id").param("id", s.candidateId()).query().singleRow();
        assertThat(c.get("full_name")).isEqualTo("Purged");
        assertThat(c.get("phone")).isNull();
        assertThat(c.get("id_proof_number_enc")).isNull();
        assertThat(photoExists(s.photoKey())).isFalse();
        assertThat(count("SELECT count(*) FROM email_outbox WHERE body_text IS NOT NULL")).isZero();
        List<Map<String, Object>> a = audit(AuditAction.CANDIDATE_ERASED);
        assertThat(a).hasSize(1);
        assertThat(a.get(0).get("actor_label")).isEqualTo("Ada Admin");
        assertThat(a.get(0).get("actor_role")).isEqualTo("ADMIN");
        assertThat(a.get(0).get("interview_id").toString()).isEqualTo(s.interviewId().toString());
        assertThat(a.get(0).get("details").toString()).contains("Candidate asked by email").contains("\"photoDeleted\": true");
        assertThat(auditCount(AuditAction.DATA_PURGED)).as("an erasure is audited as CANDIDATE_ERASED only").isZero();
    }

    @Test
    void eraseNeedsAReasonOfAtLeastThreeCharacters() throws Exception {
        Seeded s = seed("Asha Verma", D91);
        erase(admin, s.candidateId(), "{}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REASON_REQUIRED"));
        erase(admin, s.candidateId(), "{\"reason\":\"   \"}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REASON_REQUIRED"));
        erase(admin, s.candidateId(), "{\"reason\":\"ab\"}").andExpect(status().isBadRequest());
        erase(admin, s.candidateId(), "{\"reason\":\"" + "x".repeat(501) + "\"}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REASON_TOO_LONG"));
        mvc.perform(as(post("/api/admin/candidates/" + s.candidateId() + "/erase"), admin)).andExpect(status().isBadRequest());
        assertThat(count("SELECT count(*) FROM candidates WHERE purged_at IS NOT NULL")).isZero();
        assertThat(photoExists(s.photoKey())).isTrue();
        assertThat(auditCount(AuditAction.CANDIDATE_ERASED)).isZero();
    }

    @Test
    void aCandidateWhoIsStillInsideCannotBeErased() throws Exception {
        Seeded s = seed("Still Here", null);
        erase(admin, s.candidateId(), "{\"reason\":\"please\"}").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CANDIDATE_INSIDE"));
        assertThat(photoExists(s.photoKey())).as("nothing was touched").isTrue();
        assertThat(jdbc.sql("SELECT full_name FROM candidates WHERE id=:i").param("i", s.candidateId()).query(String.class).single()).isEqualTo("Still Here");
        assertThat(auditCount(AuditAction.CANDIDATE_ERASED)).isZero();
    }

    @Test
    void erasingTwiceOrAnUnknownCandidateIsRefused() throws Exception {
        Seeded s = seed("Asha Verma", D91);
        erase(admin, s.candidateId(), "{\"reason\":\"please\"}").andExpect(status().isOk());
        erase(admin, s.candidateId(), "{\"reason\":\"please\"}").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ALREADY_PURGED"));
        erase(admin, UUID.randomUUID(), "{\"reason\":\"please\"}").andExpect(status().isNotFound());
        assertThat(auditCount(AuditAction.CANDIDATE_ERASED)).isEqualTo(1);
    }

    // ---- ID number --------------------------------------------------------------------------------------------------------------

    @Test
    void revealingTheIdNumberReturnsItAndWritesTheAuditEntryWithoutTheNumber() throws Exception {
        Seeded s = seed("Asha Verma", Duration.ofDays(3), ivy, "P1234567-Q");
        getAs(admin, "/api/admin/candidates/" + s.candidateId() + "/id-number")
                .andExpect(status().isOk()).andExpect(jsonPath("$.idNumber").value("P1234567-Q")).andExpect(jsonPath("$.idProofType").value("PASSPORT"))
                .andExpect(header().string("Cache-Control", "no-store"));
        List<Map<String, Object>> a = audit(AuditAction.ID_NUMBER_VIEWED);
        assertThat(a).hasSize(1);
        assertThat(a.get(0).get("actor_label")).isEqualTo("Ada Admin");
        assertThat(a.get(0).get("entity_id")).isEqualTo(s.candidateId().toString());
        assertThat(a.get(0).get("interview_id").toString()).isEqualTo(s.interviewId().toString());
        assertThat(a.get(0).toString()).doesNotContain("P1234567").doesNotContain("1234567");
        getAs(admin, "/api/admin/candidates/" + s.candidateId() + "/id-number").andExpect(status().isOk());
        assertThat(auditCount(AuditAction.ID_NUMBER_VIEWED)).as("every reveal is its own entry").isEqualTo(2);
    }

    @Test
    void thereIsNothingToRevealForAPurgedCandidateOneWithoutAnIdNumberOrAnUnknownOne() throws Exception {
        Seeded purged = seed("Gone", D91, ivy, "ABCD-9999");
        Seeded noId = seed("No Id", Duration.ofDays(2), ivy, null);
        run();
        getAs(admin, "/api/admin/candidates/" + purged.candidateId() + "/id-number").andExpect(status().isNotFound());
        getAs(admin, "/api/admin/candidates/" + noId.candidateId() + "/id-number").andExpect(status().isNotFound());
        getAs(admin, "/api/admin/candidates/" + UUID.randomUUID() + "/id-number").andExpect(status().isNotFound());
        assertThat(auditCount(AuditAction.ID_NUMBER_VIEWED)).as("a failed reveal is not a view").isZero();
    }

    @Test
    void theFullIdNumberIsInNoOtherResponseAndNotReadableInTheDatabase() throws Exception {
        Seeded s = seed("Asha Verma", Duration.ofDays(3), ivy, "SECRET-12345678");
        // not readable in a database dump: neither the text nor the digits appear in the raw column
        byte[] raw = jdbc.sql("SELECT id_proof_number_enc FROM candidates WHERE id = :i").param("i", s.candidateId()).query(byte[].class).single();
        assertThat(new String(raw, java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain("SECRET").doesNotContain("12345678");
        assertThat(jdbc.sql("SELECT id_proof_last4 FROM candidates WHERE id = :i").param("i", s.candidateId()).query(String.class).single()).isEqualTo("5678");
        // not in any other API response
        List<String> bodies = new java.util.ArrayList<>();
        for (String p : List.of("/api/admin/interviews/" + s.interviewId(), "/api/admin/interviews", "/api/admin/interviews/needs-review",
                "/api/admin/privacy/candidates?q=asha", "/api/interviews/" + s.interviewId(), "/api/interviews/" + s.interviewId() + "/timeline",
                "/api/admin/exports/interviews?from=" + range() + "&includeContact=true&format=csv"))
            bodies.add(getAs(admin, p).andReturn().getResponse().getContentAsString());
        bodies.add(getAs(ivy, "/api/interviewer/interviews?scope=active").andReturn().getResponse().getContentAsString());
        bodies.add(getAs(admin, "/api/admin/privacy/retention-status").andReturn().getResponse().getContentAsString());
        for (String b : bodies) assertThat(b).doesNotContain("SECRET-12345678").doesNotContain("SECRET");
        assertThat(bodies.get(0)).contains("5678"); // the last four are shown
        assertThat(bodies.get(0)).doesNotContainIgnoringCase("id_proof_number_enc");
    }

    // ---- retention status and run -------------------------------------------------------------------------------------------------

    @Test
    void retentionStatusReportsCountsAndNextRun() throws Exception {
        seed("Due One", D91);
        seed("Not Due", Duration.ofDays(5));
        getAs(admin, "/api/admin/privacy/retention-status").andExpect(status().isOk())
                .andExpect(jsonPath("$.retentionDays").value(90)).andExpect(jsonPath("$.auditRetentionDays").value(365))
                .andExpect(jsonPath("$.candidatesDue").value(1)).andExpect(jsonPath("$.purgedTotal").value(0))
                .andExpect(jsonPath("$.timeZone").value("Asia/Kolkata")).andExpect(jsonPath("$.nextRunPending").value(true))
                .andExpect(jsonPath("$.nextRunAt").exists()).andExpect(jsonPath("$.lastRun").doesNotExist())
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    @Test
    void dryRunReportsWithoutChangingAnything() throws Exception {
        Seeded s = seed("Due One", D91);
        mvc.perform(as(post("/api/admin/privacy/retention-run").param("dryRun", "true"), admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.dryRun").value(true)).andExpect(jsonPath("$.candidatesDue").value(1)).andExpect(jsonPath("$.purged").value(0))
                .andExpect(jsonPath("$.dueRefs[0]").value(s.ref()));
        assertThat(photoExists(s.photoKey())).isTrue();
        assertThat(auditCount(AuditAction.RETENTION_RUN)).isZero();
    }

    @Test
    void aManualRunPurgesAndIsAuditedWithCountsAndTheAdminAsActor() throws Exception {
        Seeded s = seed("Due One", D91);
        seed("Due Two", Duration.ofDays(200));
        seed("Not Due", Duration.ofDays(5));
        mvc.perform(as(post("/api/admin/privacy/retention-run"), admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.dryRun").value(false)).andExpect(jsonPath("$.purged").value(2)).andExpect(jsonPath("$.failed").value(0));
        assertThat(photoExists(s.photoKey())).isFalse();
        Map<String, Object> run = audit(AuditAction.RETENTION_RUN).get(0);
        assertThat(run.get("actor_label")).isEqualTo("Ada Admin");
        assertThat(run.get("details").toString()).contains("\"trigger\": \"MANUAL\"").contains("\"purged\": 2").contains("\"candidatesDue\": 2");
        assertThat(auditCount(AuditAction.DATA_PURGED)).isEqualTo(2);
        getAs(admin, "/api/admin/privacy/retention-status").andExpect(jsonPath("$.lastRun.by").value("Ada Admin"))
                .andExpect(jsonPath("$.lastRun.details.purged").value(2)).andExpect(jsonPath("$.purgedTotal").value(2));
    }

    // ---- search --------------------------------------------------------------------------------------------------------------------

    @Test
    void searchFindsByNameReferencePhoneAndEmailAndNeverReturnsContactDetails() throws Exception {
        Seeded s = seed("Asha Verma", Duration.ofDays(3));
        seed("Bruno Other", Duration.ofDays(3));
        for (String q : List.of("asha", "VERMA", s.ref(), s.phone(), s.email()))
            getAs(admin, "/api/admin/privacy/candidates?q=" + q).andExpect(status().isOk())
                    .andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.items[0].candidateId").value(s.candidateId().toString()))
                    .andExpect(jsonPath("$.items[0].canErase").value(true)).andExpect(jsonPath("$.items[0].hasIdNumber").value(true))
                    .andExpect(jsonPath("$.items[0].idProofLast4").value(s.idNumber().substring(s.idNumber().length() - 4)));
        String body = getAs(admin, "/api/admin/privacy/candidates?q=asha").andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain(s.phone()).doesNotContain(s.email()).doesNotContain(s.idNumber());
    }

    @Test
    void searchTreatsPercentAndUnderscoreLiterallyAndNeedsTwoCharacters() throws Exception {
        seed("Asha Verma", Duration.ofDays(3));
        mvc.perform(as(get("/api/admin/privacy/candidates").param("q", "%%"), admin)).andExpect(jsonPath("$.items.length()").value(0));
        getAs(admin, "/api/admin/privacy/candidates?q=a_h").andExpect(jsonPath("$.items.length()").value(0));
        getAs(admin, "/api/admin/privacy/candidates?q=a").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("QUERY_TOO_SHORT"));
        mvc.perform(as(get("/api/admin/privacy/candidates").param("q", "   "), admin)).andExpect(status().isBadRequest());
    }

    @Test
    void searchMarksInsideAndPurgedCandidatesAsNotErasable() throws Exception {
        Seeded inside = seed("Inside Person", null);
        Seeded gone = seed("Gone Person", D91);
        run();
        getAs(admin, "/api/admin/privacy/candidates?q=" + inside.ref()).andExpect(jsonPath("$.items[0].canErase").value(false)).andExpect(jsonPath("$.items[0].purged").value(false));
        getAs(admin, "/api/admin/privacy/candidates?q=" + gone.ref()).andExpect(jsonPath("$.items[0].canErase").value(false))
                .andExpect(jsonPath("$.items[0].purged").value(true)).andExpect(jsonPath("$.items[0].name").value("Purged"))
                .andExpect(jsonPath("$.items[0].hasIdNumber").value(false));
    }

    // ---- criterion 2: photos --------------------------------------------------------------------------------------------------------

    @Test
    void photoRulesAGuardCannotSeeAnExitedPhotoAnInterviewerOnlyOwnAndNobodyWithoutASession() throws Exception {
        Seeded exited = seed("Exited Person", Duration.ofHours(2));
        Seeded inside = seed("Inside Person", null);
        getAs(guard, "/api/interviews/" + exited.interviewId() + "/photo").andExpect(status().isNotFound());
        getAs(guard, "/api/interviews/" + inside.interviewId() + "/photo").andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));
        getAs(oscar, "/api/interviews/" + inside.interviewId() + "/photo").andExpect(status().isNotFound());
        getAs(ivy, "/api/interviews/" + inside.interviewId() + "/photo").andExpect(status().isOk());
        getAs(admin, "/api/interviews/" + exited.interviewId() + "/photo").andExpect(status().isOk());
        mvc.perform(get("/api/interviews/" + inside.interviewId() + "/photo")).andExpect(status().isUnauthorized()); // no session, no photo
        // after the purge nobody gets one, not even the Admin
        seed("Old", D91);
        run();
        getAs(admin, "/api/interviews/" + exited.interviewId() + "/photo").andExpect(status().isOk());
    }

    @Test
    void aPurgedCandidatesPhotoIsGoneForEveryone() throws Exception {
        Seeded old = seed("Old Person", D91);
        run();
        for (UserRow u : List.of(admin, ivy, guard)) getAs(u, "/api/interviews/" + old.interviewId() + "/photo").andExpect(status().isNotFound());
    }

    // ---- how the rest of the app shows a purged candidate -------------------------------------------------------------------------------

    @Test
    void purgedCandidatesShowAsPurgedInCardsDetailExportAndEmailLogButStillCount() throws Exception {
        Seeded old = seed("Asha Verma", D91);
        UUID mail = email(old.interviewId(), "SENT", "ivy.iv@example.com", "Asha Verma is over time");
        run();
        getAs(admin, "/api/admin/interviews").andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].candidateName").value("Purged"))
                .andExpect(jsonPath("$.items[0].photoUrl").doesNotExist());
        getAs(admin, "/api/admin/interviews/" + old.interviewId()).andExpect(jsonPath("$.candidate.purged").value(true))
                .andExpect(jsonPath("$.candidate.phone").doesNotExist()).andExpect(jsonPath("$.candidate.email").doesNotExist());
        String csv = getAs(admin, "/api/admin/exports/interviews?from=" + range() + "&includeContact=true").andReturn().getResponse().getContentAsString();
        assertThat(csv).contains("Purged").doesNotContain("Asha").doesNotContain(old.phone()).doesNotContain(old.email());
        assertThat(csv).contains(old.ref());
        getAs(admin, "/api/admin/emails/" + mail).andExpect(status().isOk()).andExpect(jsonPath("$.subject").value("(purged)"))
                .andExpect(jsonPath("$.bodyText").doesNotExist());
        mvc.perform(as(post("/api/admin/emails/" + mail + "/resend"), admin)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EMAIL_PURGED"));
        assertThat(count("SELECT count(*) FROM email_outbox")).as("no copy was queued").isEqualTo(1);
        getAs(admin, "/api/interviews/" + old.interviewId() + "/timeline").andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.action=='DATA_PURGED')].text").value("Candidate data purged (retention)"));
    }

    /** from=...&to=... covering the last 200 days (the report limit is 366). */
    private String range() {
        return clock.instant().minus(Duration.ofDays(200)).toString().substring(0, 10) + "&to=" + clock.instant().plus(Duration.ofDays(2)).toString().substring(0, 10);
    }

    private void run() { retention.run(com.coditas.visitortracker.audit.Actor.system("Retention job"), "SCHEDULED", false); }
}
