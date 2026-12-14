package com.coditas.visitortracker.timer.handler;

import com.coditas.visitortracker.alert.AlertNotifier;
import com.coditas.visitortracker.alert.AlertService;
import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.audit.AuditService;
import com.coditas.visitortracker.common.events.InterviewEvent;
import com.coditas.visitortracker.interview.Interview;
import com.coditas.visitortracker.interview.InterviewRepository;
import com.coditas.visitortracker.interview.InterviewStateMachine;
import com.coditas.visitortracker.interview.InterviewStatus;
import com.coditas.visitortracker.timer.TimerService;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** The deadline of one cycle passed: open an overtime alert, or terminate when no extensions are left. */
@Component
public class DeadlineHandler {
    private static final Logger log = LoggerFactory.getLogger(DeadlineHandler.class);
    private final InterviewRepository repo;
    private final InterviewStateMachine machine = new InterviewStateMachine();
    private final AlertService alerts;
    private final AlertNotifier notifier;
    private final AuditService audit;
    private final TimerService timers;
    private final Clock clock;
    private final ApplicationEventPublisher events;

    public DeadlineHandler(InterviewRepository repo, AlertService alerts, AlertNotifier notifier, AuditService audit,
                           TimerService timers, Clock clock, ApplicationEventPublisher events) {
        this.repo = repo; this.alerts = alerts; this.notifier = notifier; this.audit = audit; this.timers = timers;
        this.clock = clock; this.events = events;
    }

    /** Idempotent: a stale, duplicate or early firing changes nothing. */
    @Transactional
    public void onDeadline(UUID interviewId, int cycleNo) {
        Interview iv = repo.lock(interviewId).orElse(null);
        if (iv == null || iv.status() == InterviewStatus.EXITED || iv.status() == InterviewStatus.TERMINATED
                || iv.currentCycleNo() != cycleNo) return;
        Instant now = clock.instant();
        if (now.isBefore(iv.deadlineAt().minusSeconds(1))) { // fired early (clock skew): try again at the real deadline
            timers.scheduleDeadline(interviewId, cycleNo, iv.deadlineAt());
            return;
        }
        Instant at = now.isBefore(iv.deadlineAt()) ? iv.deadlineAt() : now; // tolerate < 1 s early
        var d = machine.decide(iv, new InterviewStateMachine.DeadlineReached(), at);
        if (!d.allowed()) {
            log.debug("Deadline for {} ignored: {}", interviewId, d.code());
            return;
        }
        if (d.next() == InterviewStatus.OVERTIME) {
            repo.markOvertime(interviewId, iv.deadlineAt());
            audit.interview(AuditAction.OVERTIME_STARTED, Actor.system("Timer"), interviewId, Map.of("cycle", cycleNo));
            alerts.open(repo.find(interviewId).orElseThrow(), now);
            events.publishEvent(new InterviewEvent(interviewId, InterviewEvent.Type.OVERTIME));
        } else {
            repo.markTerminated(interviewId, iv.deadlineAt());
            alerts.closeOpenAlertsForInterview(interviewId, "TERMINATED");
            audit.interview(AuditAction.TERMINATED, Actor.system("Timer"), interviewId,
                    Map.of("cycle", cycleNo, "extensionsUsed", iv.extensionsUsed()));
            notifier.terminated(repo.find(interviewId).orElseThrow());
            events.publishEvent(new InterviewEvent(interviewId, InterviewEvent.Type.TERMINATED));
        }
    }
}
