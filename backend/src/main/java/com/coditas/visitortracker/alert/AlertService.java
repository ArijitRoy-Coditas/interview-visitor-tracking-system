package com.coditas.visitortracker.alert;

import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.audit.AuditService;
import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.common.Db;
import com.coditas.visitortracker.common.RequestContext;
import com.coditas.visitortracker.common.TimeScale;
import com.coditas.visitortracker.common.events.AlertEvent;
import com.coditas.visitortracker.interview.Interview;
import com.coditas.visitortracker.interview.InterviewRepository;
import com.coditas.visitortracker.interview.InterviewStatus;
import com.coditas.visitortracker.settings.Settings;
import com.coditas.visitortracker.settings.SettingsService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AlertService {
    public enum AckKind { ACKNOWLEDGED, ALREADY_ACKNOWLEDGED, OUTDATED, EXITED, TERMINATED }
    public record AckOutcome(AckKind kind, UUID interviewId, UUID alertId) {}

    private static final Duration TOKEN_GRACE = Duration.ofHours(24);

    private final JdbcClient jdbc;
    private final InterviewRepository interviews;
    private final AuditService audit;
    private final AckTokenService tokens;
    private final AlertNotifier notifier;
    private final SettingsService settings;
    private final TimeScale scale;
    private final Clock clock;
    private final ApplicationEventPublisher events;

    public AlertService(JdbcClient jdbc, InterviewRepository interviews, AuditService audit, AckTokenService tokens,
                        AlertNotifier notifier, SettingsService settings, TimeScale scale, Clock clock, ApplicationEventPublisher events) {
        this.jdbc = jdbc; this.interviews = interviews; this.audit = audit; this.tokens = tokens; this.notifier = notifier;
        this.settings = settings; this.scale = scale; this.clock = clock; this.events = events;
    }

    static final RowMapper<OvertimeAlert> MAPPER = (rs, n) -> new OvertimeAlert(
            Db.uuid(rs, "id"), Db.uuid(rs, "interview_id"), rs.getInt("cycle_no"), OvertimeAlert.Status.valueOf(rs.getString("status")),
            Db.instant(rs, "opened_at"), Db.instant(rs, "closed_at"), rs.getString("close_reason"),
            rs.getInt("reminder_interval_seconds"), rs.getInt("max_reminders"), rs.getInt("escalate_after_reminders"),
            rs.getInt("reminders_sent"), Db.instant(rs, "next_reminder_at"), Db.instant(rs, "escalated_at"),
            Db.instant(rs, "exhausted_at"), Db.instant(rs, "acknowledged_at"), Db.uuid(rs, "acknowledged_by"), rs.getString("ack_method"));

    public Optional<OvertimeAlert> find(UUID id) {
        return jdbc.sql("SELECT * FROM overtime_alerts WHERE id=:id").param("id", id).query(MAPPER).optional();
    }

    public Optional<OvertimeAlert> lockById(UUID id) {
        return jdbc.sql("SELECT * FROM overtime_alerts WHERE id=:id FOR UPDATE").param("id", id).query(MAPPER).optional();
    }

    public Optional<OvertimeAlert> findForCycleLocked(UUID interviewId, int cycle) {
        return jdbc.sql("SELECT * FROM overtime_alerts WHERE interview_id=:i AND cycle_no=:c FOR UPDATE")
                .param("i", interviewId).param("c", cycle).query(MAPPER).optional();
    }

    public Optional<OvertimeAlert> findByTokenHash(String hash) {
        return jdbc.sql("SELECT * FROM overtime_alerts WHERE ack_token_hash=:h").param("h", hash).query(MAPPER).optional();
    }

    public List<OvertimeAlert> listForInterview(UUID interviewId) {
        return jdbc.sql("SELECT * FROM overtime_alerts WHERE interview_id=:i ORDER BY cycle_no").param("i", interviewId).query(MAPPER).list();
    }

    public List<OvertimeAlert> openForInterviewer(UUID interviewerId) {
        return jdbc.sql("""
                SELECT a.* FROM overtime_alerts a JOIN interviews i ON i.id = a.interview_id
                WHERE a.status = 'OPEN' AND i.interviewer_id = :u AND i.status <> 'EXITED' ORDER BY a.opened_at
                """).param("u", interviewerId).query(MAPPER).list();
    }

    /** Opens the alert of this cycle (once) and queues the first email. Must run inside the interview's locked transaction. */
    @Transactional
    public Optional<OvertimeAlert> open(Interview iv, Instant now) {
        Settings s = settings.current();
        UUID id = UUID.randomUUID();
        String hash = tokens.hash(tokens.tokenFor(id));
        Instant next = now.plus(scale.seconds(s.reminderIntervalSeconds()));
        int n = jdbc.sql("""
                INSERT INTO overtime_alerts (id, interview_id, cycle_no, status, opened_at, reminder_interval_seconds, max_reminders,
                                             escalate_after_reminders, next_reminder_at, ack_token_hash)
                VALUES (:id, :iv, :cycle, 'OPEN', :now, :ri, :mr, :ea, :next, :hash)
                ON CONFLICT (interview_id, cycle_no) DO NOTHING
                """).param("id", id).param("iv", iv.id()).param("cycle", iv.currentCycleNo()).param("now", Db.ts(now))
                .param("ri", s.reminderIntervalSeconds()).param("mr", s.maxReminders()).param("ea", s.escalateAfterReminders())
                .param("next", Db.ts(next)).param("hash", hash).update();
        if (n == 0) return Optional.empty();
        OvertimeAlert a = find(id).orElseThrow();
        audit.interview(AuditAction.ALERT_OPENED, Actor.system("Timer"), iv.id(), Map.of("cycle", a.cycleNo()));
        notifier.alertOpened(iv, a);
        events.publishEvent(new AlertEvent(iv.id(), id, AlertEvent.Type.OPENED));
        return Optional.of(a);
    }

    /** Records "one more reminder was sent" and decides the next step. Called by the reminder handler under lock. */
    @Transactional
    public void recordReminder(Interview iv, OvertimeAlert a, Instant now) {
        int n = a.remindersSent() + 1;
        Instant next = now.plus(scale.seconds(a.reminderIntervalSeconds()));
        boolean escalate = n == a.escalateAfterReminders() && a.escalatedAt() == null;
        jdbc.sql("""
                UPDATE overtime_alerts SET reminders_sent=:n, next_reminder_at=:next,
                       escalated_at = CASE WHEN :esc THEN :now ELSE escalated_at END, version = version + 1 WHERE id=:id
                """).param("n", n).param("next", Db.ts(next)).param("esc", escalate).param("now", Db.ts(now)).param("id", a.id()).update();
        OvertimeAlert updated = find(a.id()).orElseThrow();
        audit.interview(AuditAction.REMINDER_SENT, Actor.system("Timer"), iv.id(), Map.of("n", n, "cycle", a.cycleNo()));
        notifier.reminder(iv, updated, n);
        events.publishEvent(new AlertEvent(iv.id(), a.id(), AlertEvent.Type.REMINDER));
        if (escalate) {
            audit.interview(AuditAction.ESCALATED, Actor.system("Timer"), iv.id(), Map.of("afterReminders", n));
            notifier.escalation(iv, updated);
            events.publishEvent(new AlertEvent(iv.id(), a.id(), AlertEvent.Type.ESCALATED));
        }
    }

    /** All reminders used up and the last one still unanswered: stop reminding and tell Admin. */
    @Transactional
    public void markExhausted(Interview iv, OvertimeAlert a, Instant now) {
        jdbc.sql("UPDATE overtime_alerts SET exhausted_at=:now, next_reminder_at=NULL, version=version+1 WHERE id=:id")
                .param("now", Db.ts(now)).param("id", a.id()).update();
        audit.interview(AuditAction.ALERT_EXHAUSTED, Actor.system("Timer"), iv.id(), Map.of("cycle", a.cycleNo()));
        notifier.exhausted(iv, find(a.id()).orElseThrow());
        events.publishEvent(new AlertEvent(iv.id(), a.id(), AlertEvent.Type.EXHAUSTED));
    }

    public void rescheduleReminder(UUID alertId, Instant at) {
        jdbc.sql("UPDATE overtime_alerts SET next_reminder_at=:t WHERE id=:id AND status='OPEN'").param("t", Db.ts(at)).param("id", alertId).update();
    }

    public void closeAlert(UUID alertId, String reason) {
        jdbc.sql("""
                UPDATE overtime_alerts SET status='CLOSED', closed_at=now(), close_reason=:r, next_reminder_at=NULL,
                       ack_token_expires_at = now() + interval '24 hours', version=version+1
                WHERE id=:id AND status <> 'CLOSED'
                """).param("r", reason).param("id", alertId).update();
    }

    public void closeOpenAlertsForInterview(UUID interviewId, String reason) {
        jdbc.sql("""
                UPDATE overtime_alerts SET status='CLOSED', closed_at=now(), close_reason=:r, next_reminder_at=NULL,
                       ack_token_expires_at = now() + interval '24 hours', version=version+1
                WHERE interview_id=:i AND status <> 'CLOSED'
                """).param("r", reason).param("i", interviewId).update();
    }

    /**
     * Acknowledge an alert. Safe to call twice, safe against races with Extend/Exit (same lock order: interview, then alert).
     * @param method EMAIL_LINK | DASHBOARD | ADMIN_ON_BEHALF
     */
    @Transactional
    public AckOutcome acknowledge(UUID alertId, String method, Actor actor, UUID userId, String note) {
        UUID ivId = jdbc.sql("SELECT interview_id FROM overtime_alerts WHERE id=:id").param("id", alertId).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.notFound("Alert"));
        Interview iv = interviews.lock(ivId).orElseThrow(() -> ApiException.notFound("Interview"));
        OvertimeAlert a = lockById(alertId).orElseThrow(() -> ApiException.notFound("Alert"));

        if (iv.status() == InterviewStatus.EXITED) return new AckOutcome(AckKind.EXITED, ivId, alertId);
        if (iv.status() == InterviewStatus.TERMINATED) return new AckOutcome(AckKind.TERMINATED, ivId, alertId);
        if (a.status() == OvertimeAlert.Status.CLOSED || a.cycleNo() != iv.currentCycleNo())
            return new AckOutcome(AckKind.OUTDATED, ivId, alertId);
        if (a.status() == OvertimeAlert.Status.ACKNOWLEDGED) return new AckOutcome(AckKind.ALREADY_ACKNOWLEDGED, ivId, alertId);

        jdbc.sql("""
                UPDATE overtime_alerts SET status='ACKNOWLEDGED', acknowledged_at=now(), acknowledged_by=:by, ack_method=:m,
                       ack_ip=:ip, ack_user_agent=:ua, next_reminder_at=NULL, version=version+1 WHERE id=:id
                """).param("by", userId).param("m", method).param("ip", RequestContext.ip()).param("ua", RequestContext.userAgent())
                .param("id", alertId).update();
        Map<String, Object> det = note == null || note.isBlank() ? Map.of("method", method, "cycle", a.cycleNo())
                : Map.of("method", method, "cycle", a.cycleNo(), "note", note.trim());
        audit.interview(AuditAction.ACKNOWLEDGED, actor, ivId, det);
        events.publishEvent(new AlertEvent(ivId, alertId, AlertEvent.Type.ACKNOWLEDGED));
        return new AckOutcome(AckKind.ACKNOWLEDGED, ivId, alertId);
    }

    public boolean tokenExpired(OvertimeAlert a) {
        return a.status() == OvertimeAlert.Status.CLOSED && a.closedAt() != null
                && a.closedAt().plus(TOKEN_GRACE).isBefore(clock.instant());
    }
}
