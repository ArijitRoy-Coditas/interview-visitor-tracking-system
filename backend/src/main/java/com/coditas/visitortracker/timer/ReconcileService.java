package com.coditas.visitortracker.timer;

import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.audit.AuditService;
import com.coditas.visitortracker.common.AppProperties;
import com.coditas.visitortracker.common.Db;
import com.coditas.visitortracker.common.TimeScale;
import com.coditas.visitortracker.interview.Interview;
import com.coditas.visitortracker.interview.InterviewRepository;
import com.coditas.visitortracker.settings.SettingsService;
import com.coditas.visitortracker.timer.handler.AutoStartHandler;
import com.coditas.visitortracker.timer.handler.DeadlineHandler;
import com.coditas.visitortracker.timer.handler.ReminderHandler;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Safety net. The database says what SHOULD have happened; this loop finds anything overdue (Quartz down, a job that
 * failed, a restart) and runs the same idempotent handlers, then re-creates Quartz triggers that went missing.
 */
@Service
public class ReconcileService {
    private static final Logger log = LoggerFactory.getLogger(ReconcileService.class);

    public record Result(Instant at, int deadlines, int reminders, int autoStarts, int recreated) {}

    private final JdbcClient jdbc;
    private final InterviewRepository interviews;
    private final DeadlineHandler deadlineHandler;
    private final ReminderHandler reminderHandler;
    private final AutoStartHandler autoStartHandler;
    private final TimerService timers;
    private final AuditService audit;
    private final SettingsService settings;
    private final TimeScale scale;
    private final AppProperties props;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean();
    private volatile Result last;

    public ReconcileService(JdbcClient jdbc, InterviewRepository interviews, DeadlineHandler deadlineHandler,
                            ReminderHandler reminderHandler, AutoStartHandler autoStartHandler, TimerService timers,
                            AuditService audit, SettingsService settings, TimeScale scale, AppProperties props, Clock clock) {
        this.jdbc = jdbc; this.interviews = interviews; this.deadlineHandler = deadlineHandler;
        this.reminderHandler = reminderHandler; this.autoStartHandler = autoStartHandler; this.timers = timers;
        this.audit = audit; this.settings = settings; this.scale = scale; this.props = props; this.clock = clock;
    }

    public Result last() { return last; }

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() { run(); }

    @Scheduled(fixedDelayString = "${app.reconcile-interval-ms}", initialDelayString = "${app.reconcile-interval-ms}")
    public void run() {
        if (!running.compareAndSet(false, true)) return;
        try { last = runOnce(); }
        catch (Exception e) { log.error("Reconcile failed", e); }
        finally { running.set(false); }
    }

    public Result runOnce() {
        Instant now = clock.instant();
        Instant cutoff = now.minusMillis(props.reconcileGraceMs());
        int dl = 0, rm = 0, as = 0, rc = 0;

        for (var row : jdbc.sql("""
                SELECT id, current_cycle_no, version FROM interviews
                WHERE status IN ('CHECKED_IN','IN_INTERVIEW','EXTENDED') AND deadline_at < :t
                """).param("t", Db.ts(cutoff)).query((rs, n) -> new Object[]{Db.uuid(rs, "id"), rs.getInt("current_cycle_no"), rs.getLong("version")}).list()) {
            UUID id = (UUID) row[0];
            try {
                deadlineHandler.onDeadline(id, (Integer) row[1]);
                if (changed(id, (Long) row[2])) {
                    dl++;
                    audit.interview(AuditAction.TIMER_RECONCILED, Actor.system("Reconciler"), id, Map.of("kind", "deadline"));
                }
            } catch (Exception e) { log.error("Reconcile deadline {} failed", id, e); }
        }

        for (UUID alertId : jdbc.sql("SELECT id FROM overtime_alerts WHERE status='OPEN' AND next_reminder_at < :t")
                .param("t", Db.ts(cutoff)).query(UUID.class).list()) {
            try {
                UUID ivId = jdbc.sql("SELECT interview_id FROM overtime_alerts WHERE id=:id").param("id", alertId).query(UUID.class).single();
                long before = jdbc.sql("SELECT version FROM overtime_alerts WHERE id=:id").param("id", alertId).query(Long.class).single();
                reminderHandler.onReminder(alertId);
                long after = jdbc.sql("SELECT version FROM overtime_alerts WHERE id=:id").param("id", alertId).query(Long.class).single();
                if (after != before) {
                    rm++;
                    audit.interview(AuditAction.TIMER_RECONCILED, Actor.system("Reconciler"), ivId, Map.of("kind", "reminder"));
                }
            } catch (Exception e) { log.error("Reconcile reminder {} failed", alertId, e); }
        }

        int auto = settings.current().autoStartMinutes();
        if (auto > 0) {
            Instant autoCutoff = cutoff.minus(scale.minutes(auto));
            for (UUID id : jdbc.sql("SELECT id FROM interviews WHERE status='CHECKED_IN' AND checked_in_at < :t")
                    .param("t", Db.ts(autoCutoff)).query(UUID.class).list()) {
                try { autoStartHandler.onAutoStart(id); as++; } catch (Exception e) { log.error("Reconcile autostart {} failed", id, e); }
            }
        }

        // Re-create triggers that are missing for things still pending in the future.
        for (Interview iv : jdbc.sql("SELECT * FROM interviews WHERE status IN ('CHECKED_IN','IN_INTERVIEW','EXTENDED') AND deadline_at >= :t")
                .param("t", Db.ts(cutoff)).query(InterviewRepository.MAPPER).list()) {
            if (!timers.exists(TimerService.DEADLINE, iv.id() + ":" + iv.currentCycleNo())) {
                timers.scheduleDeadline(iv.id(), iv.currentCycleNo(), iv.deadlineAt());
                rc++;
            }
            if (auto > 0 && iv.status() == com.coditas.visitortracker.interview.InterviewStatus.CHECKED_IN
                    && !timers.exists(TimerService.AUTOSTART, iv.id().toString())) {
                Instant at = iv.checkedInAt().plus(scale.minutes(auto));
                if (at.isAfter(cutoff)) { timers.scheduleAutoStart(iv.id(), at); rc++; }
            }
        }
        for (var row : jdbc.sql("SELECT id, next_reminder_at FROM overtime_alerts WHERE status='OPEN' AND next_reminder_at >= :t")
                .param("t", Db.ts(cutoff)).query((rs, n) -> new Object[]{Db.uuid(rs, "id"), Db.instant(rs, "next_reminder_at")}).list()) {
            UUID id = (UUID) row[0];
            if (!timers.exists(TimerService.REMINDER, id.toString())) { timers.scheduleReminder(id, (Instant) row[1]); rc++; }
        }

        Result r = new Result(now, dl, rm, as, rc);
        if (dl + rm + as + rc > 0) log.warn("Reconcile repaired: {} deadline(s), {} reminder(s), {} auto-start(s), {} trigger(s) re-created", dl, rm, as, rc);
        return r;
    }

    private boolean changed(UUID id, long versionBefore) {
        return interviews.find(id).map(i -> i.version() != versionBefore).orElse(false);
    }

    /** Overdue = should have fired more than the grace period ago and still hasn't. */
    public Map<String, Integer> overdueCounts() {
        Instant cutoff = clock.instant().minus(Duration.ofMillis(props.reconcileGraceMs()));
        int dl = jdbc.sql("SELECT count(*) FROM interviews WHERE status IN ('CHECKED_IN','IN_INTERVIEW','EXTENDED') AND deadline_at < :t")
                .param("t", Db.ts(cutoff)).query(Integer.class).single();
        int rm = jdbc.sql("SELECT count(*) FROM overtime_alerts WHERE status='OPEN' AND next_reminder_at < :t")
                .param("t", Db.ts(cutoff)).query(Integer.class).single();
        return Map.of("deadlines", dl, "reminders", rm);
    }
}
