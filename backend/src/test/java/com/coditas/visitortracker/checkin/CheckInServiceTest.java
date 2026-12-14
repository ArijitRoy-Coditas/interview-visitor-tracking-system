package com.coditas.visitortracker.checkin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.auth.AuthUser;
import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.interview.InterviewCommandService;
import com.coditas.visitortracker.photo.ObjectStore;
import com.coditas.visitortracker.photo.PhotoService;
import com.coditas.visitortracker.privacy.FieldEncryptor;
import com.coditas.visitortracker.support.IntegrationTestBase;
import com.coditas.visitortracker.support.TestImages;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionTemplate;

class CheckInServiceTest extends IntegrationTestBase {
    @Autowired CheckInService service;
    @Autowired ObjectStore store;
    @Autowired PhotoService photos;
    @Autowired FieldEncryptor encryptor;
    @Autowired TransactionTemplate tx;

    UserRow guard, interviewer;
    UUID room;
    byte[] photo;

    @BeforeEach
    void setUp() {
        guard = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com");
        interviewer = createUser(Role.INTERVIEWER, "Ivy Interviewer", "ivy.iv@example.com");
        room = createRoom("Room 1A");
        photo = TestImages.png(300, 200);
        for (String k : store.listKeys()) store.delete(k);
    }

    // ---- request builders -----------------------------------------------------------------------------------------

    private CheckInRequest req(String phone, String email) { return req(UUID.randomUUID(), phone, email); }

    private CheckInRequest req(UUID clientId, String phone, String email) {
        return new CheckInRequest(clientId, "Asha Verma", phone, email, "AADHAAR", "1234 5678 9012", "Java Developer",
                interviewer.id(), room, 60, false, true);
    }

    private CheckInRequest with(CheckInRequest r, String field, Object value) {
        UUID cid = r.clientRequestId();
        return switch (field) {
            case "notice" -> new CheckInRequest(cid, r.fullName(), r.phone(), r.email(), r.idProofType(), r.idProofNumber(), r.position(), r.interviewerId(), r.roomId(), r.allottedMinutes(), r.confirmRoomConflict(), (Boolean) value);
            case "phone" -> new CheckInRequest(cid, r.fullName(), (String) value, r.email(), r.idProofType(), r.idProofNumber(), r.position(), r.interviewerId(), r.roomId(), r.allottedMinutes(), r.confirmRoomConflict(), r.noticeAcknowledged());
            case "idType" -> new CheckInRequest(cid, r.fullName(), r.phone(), r.email(), (String) value, r.idProofNumber(), r.position(), r.interviewerId(), r.roomId(), r.allottedMinutes(), r.confirmRoomConflict(), r.noticeAcknowledged());
            case "idNumber" -> new CheckInRequest(cid, r.fullName(), r.phone(), r.email(), r.idProofType(), (String) value, r.position(), r.interviewerId(), r.roomId(), r.allottedMinutes(), r.confirmRoomConflict(), r.noticeAcknowledged());
            case "minutes" -> new CheckInRequest(cid, r.fullName(), r.phone(), r.email(), r.idProofType(), r.idProofNumber(), r.position(), r.interviewerId(), r.roomId(), (Integer) value, r.confirmRoomConflict(), r.noticeAcknowledged());
            case "interviewer" -> new CheckInRequest(cid, r.fullName(), r.phone(), r.email(), r.idProofType(), r.idProofNumber(), r.position(), (UUID) value, r.roomId(), r.allottedMinutes(), r.confirmRoomConflict(), r.noticeAcknowledged());
            case "room" -> new CheckInRequest(cid, r.fullName(), r.phone(), r.email(), r.idProofType(), r.idProofNumber(), r.position(), r.interviewerId(), (UUID) value, r.allottedMinutes(), r.confirmRoomConflict(), r.noticeAcknowledged());
            case "confirm" -> new CheckInRequest(cid, r.fullName(), r.phone(), r.email(), r.idProofType(), r.idProofNumber(), r.position(), r.interviewerId(), r.roomId(), r.allottedMinutes(), (Boolean) value, r.noticeAcknowledged());
            default -> throw new IllegalArgumentException(field);
        };
    }

    private int roomSeq = 0;

    /** Same request, but in a brand-new room (so the room rule does not interfere with what a test is about). */
    private CheckInRequest withRoom(CheckInRequest r) { return with(r, "room", createRoom("Spare room " + (++roomSeq))); }

    private UUID checkIn(CheckInRequest r) { return service.checkIn(r, photo, principal(guard)); }

    private ApiException rejected(CheckInRequest r) {
        assertThatThrownBy(() -> checkIn(r)).isInstanceOf(ApiException.class);
        try { checkIn(r); } catch (ApiException e) { return e; }
        throw new AssertionError();
    }

    private void assertNothingWritten() {
        assertThat(count("SELECT count(*) FROM candidates")).isZero();
        assertThat(count("SELECT count(*) FROM interviews")).isZero();
        assertThat(store.listKeys()).isEmpty();
    }

    // ---- happy path -----------------------------------------------------------------------------------------------

    @Test
    void validCheckInCreatesCandidateInterviewPhotoAndAudit() {
        Instant before = clock.instant();
        UUID id = checkIn(req(" +91 (98765) 43-210 ", "Asha.Verma@Example.com"));

        Map<String, Object> iv = jdbc.sql("SELECT * FROM interviews WHERE id=:i").param("i", id).query().singleRow();
        assertThat(iv.get("status")).isEqualTo("CHECKED_IN");
        assertThat(iv.get("allotted_minutes")).isEqualTo(60);
        assertThat(iv.get("max_extensions")).isEqualTo(2);
        assertThat(iv.get("checked_in_by")).isEqualTo(guard.id());
        assertThat(iv.get("interviewer_id")).isEqualTo(interviewer.id());
        assertThat(iv.get("notice_acknowledged")).isEqualTo(true);
        assertThat(iv.get("public_ref").toString()).matches("IV-\\d{8}-0001");
        Instant checkedIn = ((java.sql.Timestamp) iv.get("checked_in_at")).toInstant();
        Instant deadline = ((java.sql.Timestamp) iv.get("deadline_at")).toInstant();
        assertThat(checkedIn).isBetween(before.minusSeconds(1), clock.instant().plusSeconds(1));
        assertThat(Duration.between(checkedIn, deadline)).isEqualTo(Duration.ofMinutes(60));

        Map<String, Object> c = jdbc.sql("SELECT * FROM candidates").query().singleRow();
        assertThat(c.get("full_name")).isEqualTo("Asha Verma");
        assertThat(c.get("phone")).isEqualTo("+919876543210");   // spaces, brackets and dashes removed
        assertThat(c.get("email")).isEqualTo("Asha.Verma@Example.com");
        assertThat(c.get("id_proof_type")).isEqualTo("AADHAAR");

        assertThat(store.listKeys()).hasSize(1).first().asString().matches("photos/[0-9a-f-]{36}\\.jpg");
        assertThat(c.get("photo_key")).isEqualTo(store.listKeys().get(0));
        assertThat(c.get("photo_content_type")).isEqualTo("image/jpeg");
        assertThat(auditCount(AuditAction.CHECKED_IN)).isEqualTo(1);
        assertThat(audit(AuditAction.CHECKED_IN).get(0)).containsEntry("interview_id", id).containsEntry("actor_user_id", guard.id());
    }

    @Test
    void idNumberIsStoredEncryptedWithOnlyTheLastFourInTheClear() {
        checkIn(req("9876543210", "asha@example.com"));
        Map<String, Object> c = jdbc.sql("SELECT * FROM candidates").query().singleRow();
        byte[] enc = (byte[]) c.get("id_proof_number_enc");
        assertThat(c.get("id_proof_last4")).isEqualTo("9012");
        assertThat(encryptor.decrypt(enc)).isEqualTo("123456789012"); // whitespace stripped before encrypting
        assertThat(new String(enc, java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain("123456789012").doesNotContain("9012");
        // no personal data in the audit trail
        String allAudit = jdbc.sql("SELECT string_agg(coalesce(details::text,'') || coalesce(entity_id,''), ' ') FROM audit_log").query(String.class).single();
        assertThat(allAudit).doesNotContain("123456789012").doesNotContain("9876543210").doesNotContain("asha@example.com").doesNotContain("Asha");
    }

    @Test
    void idProofIsOptionalAndTypeIsNormalised() {
        checkIn(with(with(req("9876543210", "asha@example.com"), "idType", " pan "), "idNumber", "abcde1234f"));
        Map<String, Object> c = jdbc.sql("SELECT * FROM candidates").query().singleRow();
        assertThat(c.get("id_proof_type")).isEqualTo("PAN");
        assertThat(c.get("id_proof_last4")).isEqualTo("234f");

        checkIn(with(with(withRoom(req("9876543211", "other@example.com")), "idType", null), "idNumber", null));
        assertThat(jdbc.sql("SELECT id_proof_number_enc, id_proof_last4, id_proof_type FROM candidates WHERE phone='9876543211'").query().singleRow())
                .containsEntry("id_proof_number_enc", null).containsEntry("id_proof_last4", null).containsEntry("id_proof_type", null);
        // blank number == no number
        checkIn(with(with(withRoom(req("9876543212", "third@example.com")), "idType", ""), "idNumber", "   "));
        assertThat(jdbc.sql("SELECT id_proof_number_enc FROM candidates WHERE phone='9876543212'").query().singleRow()).containsEntry("id_proof_number_enc", null);
    }

    @Test
    void minutesDefaultToTheSettingWhenOmitted() {
        putSetting("default_interview_minutes", "45");
        UUID id = checkIn(with(req("9876543210", "asha@example.com"), "minutes", null));
        assertThat(interviewRepo.find(id).orElseThrow().allottedMinutes()).isEqualTo(45);
    }

    // ---- validations ----------------------------------------------------------------------------------------------

    @Test
    void noticeMustBeAcknowledged() {
        for (Boolean v : new Boolean[]{null, false}) {
            ApiException e = rejected(with(req("9876543210", "asha@example.com"), "notice", v));
            assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(e.code()).isEqualTo("NOTICE_REQUIRED");
        }
        assertNothingWritten();
    }

    @ParameterizedTest
    @ValueSource(strings = {"12345", "abcdefghij", "98765 4321x", "+", "++919876543210", "1234567890123456", "", "   ", "91-9876-"})
    void badPhonesAreRejected(String phone) {
        ApiException e = rejected(with(req("9876543210", "asha@example.com"), "phone", phone));
        assertThat(e.code()).isEqualTo("PHONE_INVALID");
        assertNothingWritten();
    }

    @ParameterizedTest
    @ValueSource(strings = {"1234567", "+1234567", "123456789012345", "+123456789012345", "(022) 2345 6789"})
    void goodPhonesAreAccepted(String phone) {
        assertThat(checkIn(with(req("9876543210", "asha@example.com"), "phone", phone))).isNotNull();
    }

    @Test
    void unknownIdTypeIsRejected() {
        ApiException e = rejected(with(req("9876543210", "asha@example.com"), "idType", "LIBRARY_CARD"));
        assertThat(e.code()).isEqualTo("ID_TYPE_INVALID");
        assertNothingWritten();
    }

    @ParameterizedTest
    @ValueSource(ints = {Integer.MIN_VALUE, -5, 0, 4, 481, 10_000})
    void allottedMinutesOutsideFiveToFourEightyAreRejected(int minutes) {
        ApiException e = rejected(with(req("9876543210", "asha@example.com"), "minutes", minutes));
        assertThat(e.code()).isEqualTo("MINUTES_INVALID");
        assertNothingWritten();
    }

    @Test
    void allottedMinutesBoundariesAreAccepted() {
        UUID a = checkIn(with(req("9876543210", "a@example.com"), "minutes", 5));
        UUID b = checkIn(with(withRoom(req("9876543211", "b@example.com")), "minutes", 480));
        assertThat(interviewRepo.find(a).orElseThrow().allottedMinutes()).isEqualTo(5);
        assertThat(interviewRepo.find(b).orElseThrow().allottedMinutes()).isEqualTo(480);
    }

    @Test
    void inactiveOrWrongRoleInterviewerIsRejected() {
        users.setActive(interviewer.id(), false);
        assertThat(rejected(req("9876543210", "asha@example.com")).code()).isEqualTo("INTERVIEWER_INACTIVE");
        UserRow admin = createUser(Role.ADMIN, "Ada Admin", "ada.min@example.com");
        assertThat(rejected(with(req("9876543210", "asha@example.com"), "interviewer", admin.id())).code()).isEqualTo("INTERVIEWER_INACTIVE");
        assertThat(rejected(with(req("9876543210", "asha@example.com"), "interviewer", UUID.randomUUID())).code()).isEqualTo("INTERVIEWER_INACTIVE");
        assertNothingWritten();
    }

    @Test
    void inactiveOrUnknownRoomIsRejected() {
        jdbc.sql("UPDATE rooms SET active=false WHERE id=:r").param("r", room).update();
        assertThat(rejected(req("9876543210", "asha@example.com")).code()).isEqualTo("ROOM_INACTIVE");
        assertThat(rejected(with(req("9876543210", "asha@example.com"), "room", UUID.randomUUID())).code()).isEqualTo("ROOM_INACTIVE");
        assertNothingWritten();
    }

    @Test
    void anInvalidPhotoIsRejectedBeforeAnythingIsWritten() {
        assertThatThrownBy(() -> service.checkIn(req("9876543210", "asha@example.com"), "not an image".getBytes(), principal(guard)))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("PHOTO_TYPE"));
        assertThatThrownBy(() -> service.checkIn(req("9876543210", "asha@example.com"), new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3, 4, 5}, principal(guard)))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("PHOTO_INVALID"));
        assertThatThrownBy(() -> service.checkIn(req("9876543210", "asha@example.com"), null, principal(guard)))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("PHOTO_REQUIRED"));
        assertNothingWritten();
    }

    // ---- duplicate rule -------------------------------------------------------------------------------------------

    @Test
    void samePhoneWhileAVisitIsOpenIs409DuplicateCandidateNamingTheVisit() {
        UUID first = checkIn(req("+91 98765 43210", "asha@example.com"));
        String ref = interviewRepo.find(first).orElseThrow().publicRef();
        ApiException e = rejected(req("+919876543210", "different@example.com")); // same number, other formatting + other email
        assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(e.code()).isEqualTo("DUPLICATE_CANDIDATE");
        assertThat(e.getMessage()).contains(ref);
        assertThat(count("SELECT count(*) FROM interviews")).isEqualTo(1);
        assertThat(store.listKeys()).hasSize(1);
    }

    @Test
    void sameEmailIgnoringCaseIsAlsoADuplicate() {
        checkIn(req("9876543210", "Asha.Verma@Example.com"));
        ApiException e = rejected(req("9123456789", "  asha.verma@EXAMPLE.com "));
        assertThat(e.code()).isEqualTo("DUPLICATE_CANDIDATE");
        assertThat(count("SELECT count(*) FROM candidates")).isEqualTo(1);
    }

    @Test
    void differentPhoneAndEmailIsFine() {
        checkIn(req("9876543210", "asha@example.com"));
        assertThat(checkIn(withRoom(req("9123456789", "bina@example.com")))).isNotNull();
        assertThat(count("SELECT count(*) FROM interviews")).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"CHECKED_IN", "IN_INTERVIEW", "OVERTIME", "EXTENDED", "TERMINATED"})
    void everyNonExitedStatusBlocksAReCheckIn(String status) {
        UUID id = checkIn(req("9876543210", "asha@example.com"));
        jdbc.sql("UPDATE interviews SET status=:s WHERE id=:i").param("s", status).param("i", id).update();
        assertThat(rejected(with(req("9876543210", "asha@example.com"), "room", createRoom("Other room"))).code()).isEqualTo("DUPLICATE_CANDIDATE");
    }

    @Test
    void theSamePersonCanCheckInAgainOnceTheFirstVisitIsExited() {
        UUID first = checkIn(req("9876543210", "asha@example.com"));
        commands.exit(first, null, principal(guard));
        UUID second = checkIn(req("9876543210", "asha@example.com"));
        assertThat(second).isNotEqualTo(first);
        assertThat(count("SELECT count(*) FROM interviews")).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM candidates")).isEqualTo(2); // MVP: one candidate row per visit
    }

    // ---- room rule ------------------------------------------------------------------------------------------------

    @Test
    void occupiedRoomInWarnModeNeedsConfirmationThenIsAudited() {
        UUID first = checkIn(req("9876543210", "asha@example.com"));
        ApiException e = rejected(req("9123456789", "bina@example.com"));
        assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(e.code()).isEqualTo("ROOM_OCCUPIED");
        assertThat(e.getMessage()).contains(interviewRepo.find(first).orElseThrow().publicRef());
        assertThat(count("SELECT count(*) FROM interviews")).isEqualTo(1);
        assertThat(store.listKeys()).hasSize(1);

        UUID second = checkIn(with(req("9123456789", "bina@example.com"), "confirm", true));
        assertThat(interviewRepo.find(second).orElseThrow().roomId()).isEqualTo(room);
        assertThat(auditCount(AuditAction.ROOM_CONFLICT_CONFIRMED)).isEqualTo(1);
        assertThat(audit(AuditAction.ROOM_CONFLICT_CONFIRMED).get(0)).containsEntry("interview_id", second);
    }

    @Test
    void confirmingWhenTheRoomIsFreeDoesNotWriteARoomConflictAuditEntry() {
        checkIn(with(req("9876543210", "asha@example.com"), "confirm", true));
        assertThat(auditCount(AuditAction.ROOM_CONFLICT_CONFIRMED)).isZero();
    }

    @Test
    void anExitedVisitDoesNotOccupyTheRoom() {
        commands.exit(checkIn(req("9876543210", "asha@example.com")), null, principal(guard));
        assertThat(checkIn(req("9123456789", "bina@example.com"))).isNotNull();
        assertThat(auditCount(AuditAction.ROOM_CONFLICT_CONFIRMED)).isZero();
    }

    @Test
    void occupiedRoomInBlockModeIsRefusedEvenWhenConfirmed() {
        putSetting("room_double_booking", "BLOCK");
        checkIn(req("9876543210", "asha@example.com"));
        for (boolean confirm : new boolean[]{false, true}) {
            ApiException e = rejected(with(req("9123456789", "bina@example.com"), "confirm", confirm));
            assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.code()).isEqualTo("ROOM_BLOCKED");
        }
        assertThat(auditCount(AuditAction.ROOM_CONFLICT_CONFIRMED)).isZero();
        assertThat(count("SELECT count(*) FROM interviews")).isEqualTo(1);
        assertThat(checkIn(with(req("9123456789", "bina@example.com"), "room", createRoom("Room 2")))).isNotNull(); // another room is fine
    }

    // ---- idempotency ----------------------------------------------------------------------------------------------

    @Test
    void theSameClientRequestIdTwiceGivesTheSameInterviewOneCandidateOnePhoto() {
        UUID cid = UUID.randomUUID();
        UUID a = checkIn(req(cid, "9876543210", "asha@example.com"));
        UUID b = checkIn(req(cid, "9876543210", "asha@example.com"));
        assertThat(b).isEqualTo(a);
        assertThat(count("SELECT count(*) FROM interviews")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM candidates")).isEqualTo(1);
        assertThat(store.listKeys()).hasSize(1);
        assertThat(auditCount(AuditAction.CHECKED_IN)).isEqualTo(1);
    }

    @Test
    void aRetryIsAnsweredFromTheStoredInterviewEvenAfterItWasExited() {
        UUID cid = UUID.randomUUID();
        UUID a = checkIn(req(cid, "9876543210", "asha@example.com"));
        commands.exit(a, null, principal(guard));
        assertThat(checkIn(req(cid, "9876543210", "asha@example.com"))).isEqualTo(a); // not "duplicate candidate"
    }

    @Test
    void concurrentRetriesOfTheSameRequestCreateOneInterviewAndLeaveOnePhoto() throws Exception {
        UUID cid = UUID.randomUUID();
        List<Object> results = runConcurrently(8, i -> checkIn(req(cid, "9876543210", "asha@example.com")));
        assertThat(results).allSatisfy(r -> assertThat(r).isInstanceOf(UUID.class));
        assertThat(results.stream().distinct().count()).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM interviews")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM candidates")).isEqualTo(1);
        assertThat(store.listKeys()).as("photos of the losing retries are deleted").hasSize(1);
    }

    @Test
    void ofManyConcurrentCheckInsOfTheSamePhoneExactlyOneWins() throws Exception {
        List<Object> results = runConcurrently(8, i -> checkIn(req("9876543210", "person" + i + "@example.com")));
        assertOneWinnerRestDuplicates(results);
    }

    @Test
    void ofManyConcurrentCheckInsOfTheSameEmailExactlyOneWins() throws Exception {
        List<Object> results = runConcurrently(8, i -> checkIn(req("98765432" + (10 + i), "same@example.com")));
        assertOneWinnerRestDuplicates(results);
    }

    private void assertOneWinnerRestDuplicates(List<Object> results) {
        assertThat(results.stream().filter(r -> r instanceof UUID)).hasSize(1);
        assertThat(results.stream().filter(r -> r instanceof ApiException)).hasSize(7)
                .allSatisfy(r -> assertThat(((ApiException) r).code()).isEqualTo("DUPLICATE_CANDIDATE"));
        assertThat(count("SELECT count(*) FROM interviews")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM candidates")).isEqualTo(1);
        assertThat(store.listKeys()).as("photos of the losers are deleted").hasSize(1);
    }

    private interface Job { Object run(int i) throws Exception; }

    private List<Object> runConcurrently(int n, Job job) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<Object>> fs = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                int idx = i;
                fs.add(pool.submit(() -> {
                    go.await();
                    try { return job.run(idx); } catch (ApiException e) { return e; }
                }));
            }
            go.countDown();
            List<Object> out = new ArrayList<>();
            for (Future<Object> f : fs) out.add(f.get());
            return out;
        } finally { pool.shutdownNow(); }
    }

    // ---- rollback -------------------------------------------------------------------------------------------------

    @Test
    void thePhotoIsDeletedAndNothingIsKeptWhenTheDatabasePartFails() {
        InterviewCommandService broken = mock(InterviewCommandService.class);
        when(broken.createCheckedIn(any(), any(), anyString(), any(), any(), anyInt(), anyBoolean(), any(AuthUser.class), anyBoolean()))
                .thenThrow(new IllegalStateException("simulated DB failure"));
        CheckInService failing = new CheckInService(jdbc, interviewRepo, broken, photos, encryptor, settingsService, tx);

        assertThatThrownBy(() -> failing.checkIn(req("9876543210", "asha@example.com"), photo, principal(guard)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("simulated");

        assertThat(store.listKeys()).as("stored photo removed again").isEmpty();
        assertThat(count("SELECT count(*) FROM candidates")).as("candidate insert rolled back").isZero();
        assertThat(count("SELECT count(*) FROM interviews")).isZero();
    }

    // ---- phone normalisation (pure) -------------------------------------------------------------------------------

    @Test
    void phoneNormalisationStripsSeparatorsButKeepsTheLeadingPlus() {
        assertThat(CheckInService.normalisePhone("+91 98765-43210")).isEqualTo("+919876543210");
        assertThat(CheckInService.normalisePhone(" (022) 2345 6789 ")).isEqualTo("02223456789");
        assertThat(CheckInService.normalisePhone("9876543210")).isEqualTo("9876543210");
        assertThatThrownBy(() -> CheckInService.normalisePhone("12-34")).isInstanceOf(ApiException.class);
    }
}
