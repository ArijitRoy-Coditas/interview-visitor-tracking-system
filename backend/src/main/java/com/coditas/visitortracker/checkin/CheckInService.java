package com.coditas.visitortracker.checkin;

import com.coditas.visitortracker.auth.AuthUser;
import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.interview.Interview;
import com.coditas.visitortracker.interview.InterviewCommandService;
import com.coditas.visitortracker.interview.InterviewRepository;
import com.coditas.visitortracker.photo.PhotoService;
import com.coditas.visitortracker.privacy.FieldEncryptor;
import com.coditas.visitortracker.settings.Settings;
import com.coditas.visitortracker.settings.SettingsService;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CheckInService {
    private static final Logger log = LoggerFactory.getLogger(CheckInService.class);
    private static final Set<String> ID_TYPES = Set.of("AADHAAR", "PAN", "PASSPORT", "DRIVING_LICENCE", "VOTER_ID", "COMPANY_ID", "OTHER");

    private final JdbcClient jdbc;
    private final InterviewRepository interviews;
    private final InterviewCommandService commands;
    private final PhotoService photos;
    private final FieldEncryptor encryptor;
    private final SettingsService settings;
    private final TransactionTemplate tx;

    public CheckInService(JdbcClient jdbc, InterviewRepository interviews, InterviewCommandService commands, PhotoService photos,
                          FieldEncryptor encryptor, SettingsService settings, TransactionTemplate tx) {
        this.jdbc = jdbc; this.interviews = interviews; this.commands = commands; this.photos = photos;
        this.encryptor = encryptor; this.settings = settings; this.tx = tx;
    }

    /** @return the interview id (an existing one when the same clientRequestId was already processed) */
    public UUID checkIn(CheckInRequest r, byte[] photoBytes, AuthUser guard) {
        Interview existing = interviews.findByClientRequestId(r.clientRequestId()).orElse(null);
        if (existing != null) return existing.id(); // idempotent retry

        if (!Boolean.TRUE.equals(r.noticeAcknowledged()))
            throw ApiException.badRequest("NOTICE_REQUIRED", "The candidate must be told about photo capture and tracking.");
        String phone = normalisePhone(r.phone());
        String idType = r.idProofType() == null || r.idProofType().isBlank() ? null : r.idProofType().trim().toUpperCase();
        if (idType != null && !ID_TYPES.contains(idType)) throw ApiException.badRequest("ID_TYPE_INVALID", "Unknown ID proof type.");
        Settings s = settings.current();
        int minutes = r.allottedMinutes() == null ? s.defaultInterviewMinutes() : r.allottedMinutes();
        if (minutes < 5 || minutes > 480) throw ApiException.badRequest("MINUTES_INVALID", "Allotted time must be between 5 and 480 minutes.");
        validateReferences(r);
        checkRules(r, phone, s);

        PhotoService.Stored photo = photos.store(photoBytes); // validated + re-encoded; before the DB transaction
        try {
            return tx.execute(status -> {
                // Serialise concurrent check-ins of the same phone OR the same email so the duplicate rule cannot be raced.
                // Keys are taken in sorted order, so two requests locking the same pair can never deadlock.
                for (String key : new TreeSet<>(List.of("phone:" + phone, "email:" + r.email().trim().toLowerCase())))
                    jdbc.sql("SELECT pg_advisory_xact_lock(hashtext(:p))").param("p", key).query().listOfRows();
                Interview again = interviews.findByClientRequestId(r.clientRequestId()).orElse(null);
                if (again != null) { photos.delete(photo.key()); return again.id(); }
                boolean roomConflictConfirmed = checkRules(r, phone, s); // re-checked inside the transaction
                String number = r.idProofNumber() == null ? null : r.idProofNumber().replaceAll("\\s+", "");
                String last4 = number == null || number.isEmpty() ? null : number.substring(Math.max(0, number.length() - 4));
                UUID candidateId = jdbc.sql("""
                        INSERT INTO candidates (full_name, phone, email, id_proof_type, id_proof_number_enc, id_proof_last4, photo_key, photo_content_type)
                        VALUES (:n, :p, :e, :t, :enc, :l4, :pk, :pct) RETURNING id
                        """).param("n", r.fullName().trim()).param("p", phone).param("e", r.email().trim())
                        .param("t", idType).param("enc", number == null || number.isEmpty() ? null : encryptor.encrypt(number))
                        .param("l4", last4).param("pk", photo.key()).param("pct", photo.contentType()).query(UUID.class).single();
                return commands.createCheckedIn(r.clientRequestId(), candidateId, r.position().trim(), r.interviewerId(), r.roomId(),
                        minutes, true, guard, roomConflictConfirmed).id();
            });
        } catch (RuntimeException e) {
            try { photos.delete(photo.key()); } catch (Exception ex) { log.warn("Could not delete orphan photo {}", photo.key()); }
            throw e;
        }
    }

    static String normalisePhone(String raw) {
        String p = raw.trim().replaceAll("[\\s()-]", "");
        String digits = p.startsWith("+") ? p.substring(1) : p;
        if (!digits.matches("\\d{7,15}")) throw ApiException.badRequest("PHONE_INVALID", "Phone must have 7 to 15 digits.");
        return p;
    }

    private void validateReferences(CheckInRequest r) {
        Boolean interviewerOk = jdbc.sql("SELECT active AND role='INTERVIEWER' FROM users WHERE id=:id").param("id", r.interviewerId())
                .query(Boolean.class).optional().orElse(false);
        if (!interviewerOk) throw ApiException.badRequest("INTERVIEWER_INACTIVE", "Interviewer is not active — pick another.");
        Boolean roomOk = jdbc.sql("SELECT active FROM rooms WHERE id=:id").param("id", r.roomId()).query(Boolean.class).optional().orElse(false);
        if (!roomOk) throw ApiException.badRequest("ROOM_INACTIVE", "Room is not available — pick another.");
    }

    /** @return true when the room is occupied and the guard confirmed to go ahead anyway (only then is it audited as a conflict) */
    private boolean checkRules(CheckInRequest r, String phone, Settings s) {
        List<String> dup = jdbc.sql("""
                SELECT i.public_ref FROM interviews i JOIN candidates c ON c.id = i.candidate_id
                WHERE i.status <> 'EXITED' AND (c.phone = :p OR lower(c.email) = lower(:e)) LIMIT 1
                """).param("p", phone).param("e", r.email().trim()).query(String.class).list();
        if (!dup.isEmpty())
            throw ApiException.conflict("DUPLICATE_CANDIDATE", "This candidate is already checked in (" + dup.get(0) + "). Mark that visit as exited first.");
        List<String> busy = jdbc.sql("SELECT public_ref FROM interviews WHERE room_id=:r AND status <> 'EXITED' LIMIT 1")
                .param("r", r.roomId()).query(String.class).list();
        if (!busy.isEmpty()) {
            if (s.blockRoomDoubleBooking())
                throw ApiException.conflict("ROOM_BLOCKED", "This room is in use (" + busy.get(0) + "). Pick another room.");
            if (!Boolean.TRUE.equals(r.confirmRoomConflict()))
                throw ApiException.conflict("ROOM_OCCUPIED", "This room is already in use (" + busy.get(0) + "). Confirm to continue anyway.");
            return true;
        }
        return false;
    }
}
