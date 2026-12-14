package com.coditas.visitortracker.privacy;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

import com.coditas.visitortracker.photo.ObjectStore;
import com.coditas.visitortracker.support.IntegrationTestBase;
import com.coditas.visitortracker.support.TestImages;
import com.coditas.visitortracker.user.Role;
import com.coditas.visitortracker.user.UserRow;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Shared fixtures of the Module 11 tests: candidates with a real photo object, an encrypted ID number and e-mails. */
abstract class PrivacyTestBase extends IntegrationTestBase {
    @Autowired MockMvc mvc;
    @Autowired ObjectStore store;
    @Autowired FieldEncryptor encryptor;
    @Autowired RetentionService retention;
    UserRow admin, guard, ivy, oscar;
    UUID roomA;
    private int seq = 0;

    record Seeded(UUID candidateId, UUID interviewId, String ref, String photoKey, String name, String phone, String email, String idNumber) {}

    @BeforeEach
    void setUpPrivacyUsers() {
        for (String k : store.listKeys()) store.delete(k);
        admin = createUser(Role.ADMIN, "Ada Admin", "ada.min@example.com");
        guard = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com");
        ivy = createUser(Role.INTERVIEWER, "Ivy Interviewer", "ivy.iv@example.com");
        oscar = createUser(Role.INTERVIEWER, "Oscar Other", "oscar.other@example.com");
        roomA = createRoom("Room A");
    }

    MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, UserRow u) { return b.with(authentication(authToken(u))).with(csrf()); }

    /** An interview that exited {@code exitedAgo} ago (null = still inside), with photo object, phone, email and ID number. */
    Seeded seed(String name, Duration exitedAgo) { return seed(name, exitedAgo, ivy, "ID-" + (1000 + seq + 1) + "-XYZ"); }

    Seeded seed(String name, Duration exitedAgo, UserRow interviewer, String idNumber) {
        int n = ++seq;
        String phone = "98" + String.format("%08d", 10_000_000 + n);
        String email = "cand" + n + "@mail.test";
        String key = exitedAgo == null && false ? null : "photos/" + UUID.randomUUID() + ".jpg";
        store.put(key, TestImages.jpeg(120, 90));
        UUID cand = jdbc.sql("""
                INSERT INTO candidates (full_name, phone, email, id_proof_type, id_proof_number_enc, id_proof_last4, photo_key, photo_content_type)
                VALUES (:n, :p, :e, 'PASSPORT', :enc, :l4, :k, 'image/jpeg') RETURNING id
                """).param("n", name).param("p", phone).param("e", email).param("enc", idNumber == null ? null : encryptor.encrypt(idNumber))
                .param("l4", idNumber == null ? null : idNumber.substring(Math.max(0, idNumber.length() - 4))).param("k", key)
                .query(UUID.class).single();
        Instant now = clock.instant();
        Instant checkedIn = (exitedAgo == null ? now.minus(Duration.ofMinutes(20)) : now.minus(exitedAgo).minus(Duration.ofMinutes(45)));
        Instant exited = exitedAgo == null ? null : now.minus(exitedAgo);
        String ref = "IV-P-" + String.format("%04d", n);
        UUID iv = jdbc.sql("""
                INSERT INTO interviews (public_ref, client_request_id, candidate_id, position, interviewer_id, room_id, checked_in_by, status,
                       allotted_minutes, max_extensions, extensions_used, deadline_at, checked_in_at, exited_at, exit_type, status_at_exit)
                VALUES (:ref, gen_random_uuid(), :cand, 'Developer', :iv, :room, :guard, :status, 60, 2, 0,
                        :cin + interval '60 minutes', :cin, :out, :type, :sae)
                RETURNING id
                """).param("ref", ref).param("cand", cand).param("iv", interviewer.id()).param("room", roomA).param("guard", guard.id())
                .param("status", exited == null ? "IN_INTERVIEW" : "EXITED")
                .param("cin", com.coditas.visitortracker.common.Db.ts(checkedIn)).param("out", com.coditas.visitortracker.common.Db.ts(exited))
                .param("type", exited == null ? null : "NORMAL").param("sae", exited == null ? null : "IN_INTERVIEW")
                .query(UUID.class).single();
        return new Seeded(cand, iv, ref, key, name, phone, email, idNumber);
    }

    /** An e-mail about the interview (alert mail to the interviewer, contains the candidate's name). */
    UUID email(UUID interviewId, String status, String to, String body) {
        return jdbc.sql("""
                INSERT INTO email_outbox (type, interview_id, to_address, cc_addresses, subject, body_html, body_text, status, idempotency_key, last_error)
                VALUES ('OVERTIME_ALERT', :iv, :to, 'hr@example.com', :subj, :body, :body, :st, gen_random_uuid()::text, :err) RETURNING id
                """).param("iv", interviewId).param("to", to).param("subj", "Interview over time - " + body)
                .param("body", body).param("st", status).param("err", "FAILED".equals(status) ? "550 mailbox " + to + " unavailable" : null)
                .query(UUID.class).single();
    }

    boolean photoExists(String key) { return store.get(key).isPresent(); }
}
