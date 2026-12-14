package com.coditas.visitortracker.timer.handler;

import com.coditas.visitortracker.alert.AlertService;
import com.coditas.visitortracker.alert.OvertimeAlert;
import com.coditas.visitortracker.interview.Interview;
import com.coditas.visitortracker.interview.InterviewRepository;
import com.coditas.visitortracker.interview.InterviewStatus;
import com.coditas.visitortracker.timer.TimerService;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** A reminder is due: send the next one, or (after the last one went unanswered for a full interval) tell Admin. */
@Component
public class ReminderHandler {
    private final InterviewRepository repo;
    private final AlertService alerts;
    private final TimerService timers;
    private final Clock clock;

    public ReminderHandler(InterviewRepository repo, AlertService alerts, TimerService timers, Clock clock) {
        this.repo = repo; this.alerts = alerts; this.timers = timers; this.clock = clock;
    }

    @Transactional
    public void onReminder(UUID alertId) {
        OvertimeAlert peek = alerts.find(alertId).orElse(null);
        if (peek == null) return;
        Interview iv = repo.lock(peek.interviewId()).orElse(null); // same lock order everywhere: interview, then alert
        if (iv == null || iv.status() == InterviewStatus.EXITED || iv.status() == InterviewStatus.TERMINATED) return;
        OvertimeAlert a = alerts.lockById(alertId).orElse(null);
        if (a == null || a.status() != OvertimeAlert.Status.OPEN || a.nextReminderAt() == null
                || a.cycleNo() != iv.currentCycleNo()) return;
        Instant now = clock.instant();
        if (now.isBefore(a.nextReminderAt().minusSeconds(1))) {
            timers.scheduleReminder(alertId, a.nextReminderAt());
            return;
        }
        if (a.remindersSent() < a.maxReminders()) alerts.recordReminder(iv, a, now);
        else if (a.exhaustedAt() == null) alerts.markExhausted(iv, a, now);
    }
}
