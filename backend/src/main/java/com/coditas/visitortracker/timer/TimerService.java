package com.coditas.visitortracker.timer;

import com.coditas.visitortracker.alert.AlertService;
import com.coditas.visitortracker.alert.OvertimeAlert;
import com.coditas.visitortracker.common.TimeScale;
import com.coditas.visitortracker.common.events.AlertEvent;
import com.coditas.visitortracker.common.events.InterviewEvent;
import com.coditas.visitortracker.interview.Interview;
import com.coditas.visitortracker.interview.InterviewRepository;
import com.coditas.visitortracker.settings.SettingsService;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import org.quartz.JobBuilder;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * The only class that talks to Quartz. One-shot jobs, persisted in PostgreSQL, so a restart loses nothing:
 *   deadline:{interviewId}:{cycle}   reminder:{alertId}   autostart:{interviewId}
 * Scheduling is "delete then create", so calling it twice is harmless. Quartz is an accelerator; the database is the
 * truth and {@link ReconcileService} repairs anything Quartz missed.
 */
@Service
public class TimerService {
    private static final Logger log = LoggerFactory.getLogger(TimerService.class);
    public static final String DEADLINE = "deadline", REMINDER = "reminder", AUTOSTART = "autostart";

    private final Scheduler scheduler;
    private final InterviewRepository interviews;
    private final AlertService alerts;
    private final SettingsService settings;
    private final TimeScale scale;
    private final JdbcClient jdbc;

    public TimerService(Scheduler scheduler, InterviewRepository interviews, AlertService alerts, SettingsService settings,
                        TimeScale scale, JdbcClient jdbc) {
        this.scheduler = scheduler; this.interviews = interviews; this.alerts = alerts; this.settings = settings;
        this.scale = scale; this.jdbc = jdbc;
    }

    // ---- scheduling API --------------------------------------------------------------------------------------------

    // Keys are unique per due time ("{id}:{epochMillis}"): a job that re-schedules itself must never reuse the key it is
    // running under, because Quartz deletes that key when the running job completes (and would delete the new trigger).

    public void scheduleDeadline(UUID interviewId, int cycle, Instant at) {
        String prefix = interviewId + ":" + cycle;
        schedule(DEADLINE, prefix, prefix + ":" + at.toEpochMilli(), DEADLINE, interviewId, cycle, at);
    }

    public void scheduleReminder(UUID alertId, Instant at) {
        schedule(REMINDER, alertId.toString(), alertId + ":" + at.toEpochMilli(), REMINDER, alertId, 0, at);
    }

    public void scheduleAutoStart(UUID interviewId, Instant at) {
        schedule(AUTOSTART, interviewId.toString(), interviewId.toString(), AUTOSTART, interviewId, 0, at);
    }

    public void cancelReminder(UUID alertId) { deleteAll(REMINDER, alertId.toString()); }

    public void cancelAutoStart(UUID interviewId) { deleteAll(AUTOSTART, interviewId.toString()); }

    public void cancelDeadlines(UUID interviewId, int upToCycle) {
        for (int c = 0; c <= upToCycle + 1; c++) deleteAll(DEADLINE, interviewId + ":" + c);
    }

    public void cancelReminders(UUID interviewId) {
        for (UUID id : alertIds(interviewId)) cancelReminder(id);
    }

    public void cancelAllFor(UUID interviewId) {
        int cycle = interviews.find(interviewId).map(Interview::currentCycleNo).orElse(5);
        cancelDeadlines(interviewId, cycle);
        cancelAutoStart(interviewId);
        cancelReminders(interviewId);
    }

    /** True if a job exists whose name is {@code name} or starts with {@code name + ":"}. */
    public boolean exists(String group, String name) { return !keys(group, name).isEmpty(); }

    private List<JobKey> keys(String group, String name) {
        try {
            return scheduler.getJobKeys(org.quartz.impl.matchers.GroupMatcher.jobGroupEquals(group)).stream()
                    .filter(k -> k.getName().equals(name) || k.getName().startsWith(name + ":")).toList();
        } catch (SchedulerException e) { return List.of(); }
    }

    public int count(String group) {
        try { return scheduler.getJobKeys(org.quartz.impl.matchers.GroupMatcher.jobGroupEquals(group)).size(); }
        catch (SchedulerException e) { return -1; }
    }

    public String schedulerState() {
        try {
            return scheduler.isShutdown() ? "SHUTDOWN" : scheduler.isInStandbyMode() ? "STANDBY" : "RUNNING";
        } catch (SchedulerException e) { return "UNKNOWN"; }
    }

    private List<UUID> alertIds(UUID interviewId) {
        return jdbc.sql("SELECT id FROM overtime_alerts WHERE interview_id=:i").param("i", interviewId).query(UUID.class).list();
    }

    private void schedule(String group, String prefix, String name, String kind, UUID id, int cycle, Instant at) {
        try {
            deleteAll(group, prefix);
            JobKey key = new JobKey(name, group);
            JobDetail job = JobBuilder.newJob(TimerJob.class).withIdentity(key).storeDurably(false)
                    .usingJobData(new JobDataMap(java.util.Map.of("kind", kind, "id", id.toString(), "cycle", cycle))).build();
            Trigger trigger = TriggerBuilder.newTrigger().withIdentity(name, group).startAt(Date.from(at))
                    .withSchedule(SimpleScheduleBuilder.simpleSchedule().withMisfireHandlingInstructionFireNow()).build();
            scheduler.scheduleJob(job, trigger);
        } catch (SchedulerException e) {
            // Not fatal: the reconcile loop re-creates missing timers. But never silent.
            log.error("Could not schedule {} {} at {}", kind, name, at, e);
        }
    }

    private void deleteAll(String group, String name) {
        for (JobKey k : keys(group, name)) {
            try { scheduler.deleteJob(k); } catch (SchedulerException e) { log.error("Could not cancel {}", k, e); }
        }
    }

    // ---- reactions to what happened (run after the business transaction committed) ---------------------------------

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onInterview(InterviewEvent e) {
        Interview iv = interviews.find(e.interviewId()).orElse(null);
        if (iv == null) return;
        switch (e.type()) {
            case CHECKED_IN -> {
                scheduleDeadline(iv.id(), iv.currentCycleNo(), iv.deadlineAt());
                int auto = settings.current().autoStartMinutes();
                if (auto > 0) scheduleAutoStart(iv.id(), iv.checkedInAt().plus(scale.minutes(auto)));
            }
            case STARTED -> cancelAutoStart(iv.id());
            case EXTENDED -> {
                cancelReminders(iv.id());
                scheduleDeadline(iv.id(), iv.currentCycleNo(), iv.deadlineAt());
            }
            case TERMINATED, EXITED -> cancelAllFor(iv.id());
            default -> { }
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onAlert(AlertEvent e) {
        OvertimeAlert a = alerts.find(e.alertId()).orElse(null);
        if (a == null) return;
        if (a.status() == OvertimeAlert.Status.OPEN && a.nextReminderAt() != null) scheduleReminder(a.id(), a.nextReminderAt());
        else cancelReminder(a.id());
    }
}
