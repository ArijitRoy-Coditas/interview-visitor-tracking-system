package com.coditas.visitortracker.interview;

import com.coditas.visitortracker.alert.AlertService;
import com.coditas.visitortracker.alert.OvertimeAlert;
import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.audit.AuditService;
import com.coditas.visitortracker.auth.AuthUser;
import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.common.Db;
import com.coditas.visitortracker.common.TimeScale;
import com.coditas.visitortracker.common.events.InterviewEvent;
import com.coditas.visitortracker.settings.Settings;
import com.coditas.visitortracker.settings.SettingsService;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The ONLY place that changes an interview's status on behalf of a user. Every command:
 * lock the row -> re-read state -> ask the state machine -> write -> audit -> publish event (delivered after commit).
 */
@Service
public class InterviewCommandService {
    private final InterviewRepository repo;
    private final InterviewStateMachine machine = new InterviewStateMachine();
    private final AlertService alerts;
    private final AuditService audit;
    private final SettingsService settings;
    private final TimeScale scale;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    private final JdbcClient jdbc;

    public InterviewCommandService(InterviewRepository repo, AlertService alerts, AuditService audit, SettingsService settings,
                                   TimeScale scale, Clock clock, ApplicationEventPublisher events, JdbcClient jdbc) {
        this.repo = repo; this.alerts = alerts; this.audit = audit; this.settings = settings; this.scale = scale;
        this.clock = clock; this.events = events; this.jdbc = jdbc;
    }

    private Interview lockOrThrow(UUID id) { return repo.lock(id).orElseThrow(() -> ApiException.notFound("Interview")); }

    private static ApiException conflict(InterviewStateMachine.Decision d) {
        return ApiException.conflict(d.code(), d.message());
    }

    /** T1: creates the interview in CHECKED_IN with its first deadline (server time). */
    @Transactional
    public Interview createCheckedIn(UUID clientRequestId, UUID candidateId, String position, UUID interviewerId, UUID roomId,
                                     int allottedMinutes, boolean noticeAck, AuthUser guard, boolean roomConflictConfirmed) {
        Settings s = settings.current();
        Instant now = clock.instant();
        String ref = repo.nextRef(now.atZone(s.companyTimezone()).toLocalDate());
        Instant deadline = now.plus(scale.minutes(allottedMinutes));
        UUID id = repo.insert(ref, clientRequestId, candidateId, position, interviewerId, roomId, guard.id(), noticeAck,
                allottedMinutes, s.maxExtensions(), now, deadline);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("ref", ref);
        d.put("allottedMinutes", allottedMinutes);
        d.put("deadlineAt", deadline.toString());
        audit.interview(AuditAction.CHECKED_IN, Actor.user(guard), id, d);
        if (roomConflictConfirmed) audit.interview(AuditAction.ROOM_CONFLICT_CONFIRMED, Actor.user(guard), id, Map.of("roomId", roomId.toString()));
        events.publishEvent(new InterviewEvent(id, InterviewEvent.Type.CHECKED_IN));
        return repo.find(id).orElseThrow();
    }

    /** T2 by the interviewer (optional "Start interview" button). Idempotent. */
    @Transactional
    public Interview start(UUID id, AuthUser interviewer) {
        Interview iv = lockOrThrow(id);
        if (!iv.interviewerId().equals(interviewer.id())) throw ApiException.notFound("Interview");
        if (iv.status() == InterviewStatus.IN_INTERVIEW) return iv;
        var d = machine.decide(iv, new InterviewStateMachine.Start(), clock.instant());
        if (!d.allowed()) throw conflict(d);
        repo.markStarted(id, clock.instant());
        audit.interview(AuditAction.STARTED, Actor.user(interviewer), id, Map.of("manual", true));
        events.publishEvent(new InterviewEvent(id, InterviewEvent.Type.STARTED));
        return repo.find(id).orElseThrow();
    }

    /** T2 by the system after auto_start_minutes. Quietly does nothing if no longer applicable. */
    @Transactional
    public void autoStart(UUID id) {
        Interview iv = repo.lock(id).orElse(null);
        if (iv == null || iv.status() != InterviewStatus.CHECKED_IN) return;
        repo.markStarted(id, clock.instant());
        audit.interview(AuditAction.STARTED, Actor.system("Timer"), id, Map.of("manual", false));
        events.publishEvent(new InterviewEvent(id, InterviewEvent.Type.STARTED));
    }

    /**
     * T4. Only after acknowledgement, only while extensions remain. Double clicks are safe: if the same extension
     * was just applied (client's expectedExtensionsUsed is one behind), the current state is returned.
     */
    @Transactional
    public Interview extend(UUID id, Integer expectedExtensionsUsed, AuthUser guard) {
        Interview iv = lockOrThrow(id);
        if (expectedExtensionsUsed != null && iv.status() == InterviewStatus.EXTENDED
                && iv.extensionsUsed() == expectedExtensionsUsed + 1) {
            return iv; // same click already applied
        }
        OvertimeAlert alert = alerts.findForCycleLocked(iv.id(), iv.currentCycleNo()).orElse(null);
        boolean acked = alert != null && alert.status() == OvertimeAlert.Status.ACKNOWLEDGED;
        Instant now = clock.instant();
        var d = machine.decide(iv, new InterviewStateMachine.Extend(acked), now);
        if (!d.allowed()) throw conflict(d);

        Settings s = settings.current();
        Instant newDeadline = now.plus(scale.minutes(s.extensionMinutes()));
        int extNo = iv.extensionsUsed() + 1;
        repo.markExtended(id, newDeadline);
        jdbc.sql("""
                INSERT INTO interview_extensions (interview_id, extension_no, minutes, extended_by, extended_at, previous_deadline, new_deadline, alert_id)
                VALUES (:iv, :no, :min, :by, :at, :prev, :new, :alert)
                """).param("iv", id).param("no", extNo).param("min", s.extensionMinutes()).param("by", guard.id())
                .param("at", Db.ts(now)).param("prev", Db.ts(iv.deadlineAt())).param("new", Db.ts(newDeadline)).param("alert", alert.id()).update();
        alerts.closeAlert(alert.id(), "EXTENDED");
        Map<String, Object> det = new LinkedHashMap<>();
        det.put("extensionNo", extNo);
        det.put("max", iv.maxExtensions());
        det.put("newDeadline", newDeadline.toString());
        audit.interview(AuditAction.EXTENDED, Actor.user(guard), id, det);
        events.publishEvent(new InterviewEvent(id, InterviewEvent.Type.EXTENDED));
        return repo.find(id).orElseThrow();
    }

    public record ExitRequest(Instant exitedAt, String note) {}

    /** T7 by the guard. Idempotent. */
    @Transactional
    public Interview exit(UUID id, ExitRequest req, AuthUser guard) {
        Interview iv = lockOrThrow(id);
        if (iv.status() == InterviewStatus.EXITED) return iv;
        return doExit(iv, req == null ? null : req.exitedAt(), req == null ? null : req.note(), "NORMAL", Actor.user(guard), guard.id());
    }

    /** T7 by an Admin for stale interviews. A note is mandatory. */
    @Transactional
    public Interview forceExit(UUID id, String note, AuthUser admin) {
        if (note == null || note.isBlank()) throw ApiException.badRequest("NOTE_REQUIRED", "Please enter a note explaining why.");
        Interview iv = lockOrThrow(id);
        if (iv.status() == InterviewStatus.EXITED) return iv;
        audit.interview(AuditAction.ADMIN_FORCED_EXIT, Actor.user(admin), id, Map.of("note", note.trim()));
        return doExit(iv, null, note.trim(), "ADMIN_FORCED", Actor.user(admin), admin.id());
    }

    /** T7 by the end-of-day closer. */
    @Transactional
    public void autoClose(UUID id, Instant boundary) {
        Interview iv = repo.lock(id).orElse(null);
        if (iv == null || iv.status() == InterviewStatus.EXITED) return;
        Instant at = boundary.isBefore(iv.checkedInAt()) ? clock.instant() : boundary;
        audit.interview(AuditAction.AUTO_CLOSED, Actor.system("End-of-day closer"), id, Map.of("statusAtClose", iv.status().name()));
        doExit(iv, at, "Closed automatically at end of day", "AUTO_CLOSED", Actor.system("End-of-day closer"), null);
    }

    private Interview doExit(Interview iv, Instant requested, String note, String exitType, Actor actor, UUID exitedBy) {
        Instant now = clock.instant();
        Instant at = now;
        boolean backdated = false;
        if (requested != null) {
            if (requested.isAfter(now.plusSeconds(5)))
                throw ApiException.badRequest("EXIT_TIME_IN_FUTURE", "The exit time cannot be in the future.");
            if (requested.isBefore(iv.checkedInAt()))
                throw ApiException.badRequest("EXIT_BEFORE_CHECKIN", "The exit time cannot be before check-in.");
            at = requested.isAfter(now) ? now : requested;
            backdated = exitType.equals("NORMAL") && at.isBefore(now.minusSeconds(60));
        }
        var d = machine.decide(iv, new InterviewStateMachine.Exit(), now);
        if (!d.allowed()) throw conflict(d);
        repo.markExited(iv.id(), at, exitedBy, exitType, iv.status().name(), backdated, note == null || note.isBlank() ? null : note.trim());
        alerts.closeOpenAlertsForInterview(iv.id(), "EXITED");
        Map<String, Object> det = new LinkedHashMap<>();
        det.put("statusAtExit", iv.status().name());
        det.put("exitType", exitType);
        det.put("backdated", backdated);
        if (note != null && !note.isBlank()) det.put("note", note.trim());
        audit.interview(AuditAction.EXITED, actor, iv.id(), det);
        if (backdated) audit.interview(AuditAction.EXIT_BACKDATED, actor, iv.id(), Map.of("exitedAt", at.toString()));
        events.publishEvent(new InterviewEvent(iv.id(), InterviewEvent.Type.EXITED));
        return repo.find(iv.id()).orElseThrow();
    }

    /** Phase 2: the interviewer says the candidate already left. Does NOT change the status. */
    @Transactional
    public Interview setLeftFlag(UUID id, AuthUser interviewer) {
        Interview iv = lockOrThrow(id);
        if (!iv.interviewerId().equals(interviewer.id())) throw ApiException.notFound("Interview");
        if (iv.status() == InterviewStatus.EXITED) throw new ApiException(HttpStatus.CONFLICT, "ALREADY_EXITED", "The candidate has already been marked as exited.");
        if (!iv.leftFlag()) {
            repo.setLeftFlag(id);
            audit.interview(AuditAction.LEFT_FLAG_SET, Actor.user(interviewer), id, null);
            events.publishEvent(new InterviewEvent(id, InterviewEvent.Type.UPDATED));
        }
        return repo.find(id).orElseThrow();
    }
}
