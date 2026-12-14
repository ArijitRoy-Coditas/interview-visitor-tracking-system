package com.coditas.visitortracker.support;

import com.coditas.visitortracker.common.events.AlertEvent;
import com.coditas.visitortracker.common.events.EmailFailedEvent;
import com.coditas.visitortracker.common.events.InterviewEvent;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** Remembers the domain events that were delivered AFTER a successful commit (what the rest of the system would see). */
public class TestEventLog {
    private final List<Object> all = new CopyOnWriteArrayList<>();

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void interview(InterviewEvent e) { all.add(e); }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void alert(AlertEvent e) { all.add(e); }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void emailFailed(EmailFailedEvent e) { all.add(e); }

    public void clear() { all.clear(); }
    public List<Object> all() { return all; }

    public List<InterviewEvent.Type> interviewTypes(UUID interviewId) {
        return all.stream().filter(InterviewEvent.class::isInstance).map(InterviewEvent.class::cast)
                .filter(e -> e.interviewId().equals(interviewId)).map(InterviewEvent::type).toList();
    }

    public List<AlertEvent.Type> alertTypes(UUID interviewId) {
        return all.stream().filter(AlertEvent.class::isInstance).map(AlertEvent.class::cast)
                .filter(e -> e.interviewId().equals(interviewId)).map(AlertEvent::type).toList();
    }

    public List<EmailFailedEvent> emailFailures() {
        return all.stream().filter(EmailFailedEvent.class::isInstance).map(EmailFailedEvent.class::cast).toList();
    }
}
