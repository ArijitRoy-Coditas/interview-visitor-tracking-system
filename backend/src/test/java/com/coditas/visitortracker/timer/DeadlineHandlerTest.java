package com.coditas.visitortracker.timer;

import static com.coditas.visitortracker.timer.Fixtures.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.coditas.visitortracker.alert.AlertNotifier;
import com.coditas.visitortracker.alert.AlertService;
import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.audit.AuditService;
import com.coditas.visitortracker.common.events.InterviewEvent;
import com.coditas.visitortracker.interview.Interview;
import com.coditas.visitortracker.interview.InterviewRepository;
import com.coditas.visitortracker.interview.InterviewStatus;
import com.coditas.visitortracker.timer.handler.DeadlineHandler;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

class DeadlineHandlerTest {
    InterviewRepository repo = mock(InterviewRepository.class);
    AlertService alerts = mock(AlertService.class);
    AlertNotifier notifier = mock(AlertNotifier.class);
    AuditService audit = mock(AuditService.class);
    TimerService timers = mock(TimerService.class);
    ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    UUID id = UUID.randomUUID();
    Instant deadline = T0;
    DeadlineHandler handler;

    DeadlineHandler at(Instant now) {
        return new DeadlineHandler(repo, alerts, notifier, audit, timers, Clock.fixed(now, ZoneOffset.UTC), events);
    }

    @BeforeEach void setUp() { handler = at(deadline.plusSeconds(1)); }

    void given(Interview iv) { when(repo.lock(id)).thenReturn(Optional.of(iv)); when(repo.find(id)).thenReturn(Optional.of(iv)); }

    @Test void exitedInterviewIsIgnored() {
        given(interview(id, InterviewStatus.EXITED, 0, 0, 2, deadline));
        handler.onDeadline(id, 0);
        verify(repo, never()).markOvertime(any(), any());
        verifyNoInteractions(alerts, notifier, events);
    }

    @Test void terminatedInterviewIsIgnored() {
        given(interview(id, InterviewStatus.TERMINATED, 2, 2, 2, deadline));
        handler.onDeadline(id, 2);
        verifyNoInteractions(alerts, notifier, events);
    }

    @Test void missingInterviewIsIgnored() {
        when(repo.lock(id)).thenReturn(Optional.empty());
        handler.onDeadline(id, 0);
        verifyNoInteractions(alerts, events);
    }

    @Test void staleCycleIsIgnored() { // an extension already moved the interview to cycle 1
        given(interview(id, InterviewStatus.EXTENDED, 1, 1, 2, deadline.plusSeconds(900)));
        handler.onDeadline(id, 0);
        verifyNoInteractions(alerts, notifier, events);
        verify(repo, never()).markOvertime(any(), any());
    }

    @Test void firedEarlyIsRescheduledAtTheRealDeadline() {
        handler = at(deadline.minusSeconds(30));
        given(interview(id, InterviewStatus.IN_INTERVIEW, 0, 0, 2, deadline));
        handler.onDeadline(id, 0);
        verify(timers).scheduleDeadline(id, 0, deadline);
        verifyNoInteractions(alerts, events);
    }

    @Test void halfASecondEarlyIsTolerated() {
        handler = at(deadline.minusMillis(500));
        given(interview(id, InterviewStatus.IN_INTERVIEW, 0, 0, 2, deadline));
        handler.onDeadline(id, 0);
        verify(repo).markOvertime(id, deadline);
    }

    @Test void deadlineWithExtensionsLeftOpensAnAlert() {
        given(interview(id, InterviewStatus.IN_INTERVIEW, 0, 0, 2, deadline));
        handler.onDeadline(id, 0);
        verify(repo).markOvertime(id, deadline);
        verify(audit).interview(eq(AuditAction.OVERTIME_STARTED), any(), eq(id), any());
        verify(alerts).open(any(Interview.class), eq(deadline.plusSeconds(1)));
        verify(events).publishEvent(new InterviewEvent(id, InterviewEvent.Type.OVERTIME));
        verify(repo, never()).markTerminated(any(), any());
    }

    @Test void deadlineOfAnExtendedInterviewWithOneExtensionLeftOpensAnAlert() {
        given(interview(id, InterviewStatus.EXTENDED, 1, 1, 2, deadline));
        handler.onDeadline(id, 1);
        verify(alerts).open(any(), any());
    }

    @Test void lastDeadlineTerminatesWithoutAnAlert() {
        given(interview(id, InterviewStatus.EXTENDED, 2, 2, 2, deadline));
        handler.onDeadline(id, 2);
        verify(repo).markTerminated(id, deadline);
        verify(alerts).closeOpenAlertsForInterview(id, "TERMINATED");
        verify(notifier).terminated(any());
        verify(audit).interview(eq(AuditAction.TERMINATED), any(), eq(id), any());
        verify(events).publishEvent(new InterviewEvent(id, InterviewEvent.Type.TERMINATED));
        verify(alerts, never()).open(any(), any());
    }

    @Test void noExtensionsAllowedTerminatesAtTheFirstDeadline() { // max_extensions = 0
        given(interview(id, InterviewStatus.IN_INTERVIEW, 0, 0, 0, deadline));
        handler.onDeadline(id, 0);
        verify(repo).markTerminated(id, deadline);
        verify(alerts, never()).open(any(), any());
    }

    @Test void replayAfterOvertimeChangesNothing() { // the same job fires twice: second time the status is already OVERTIME
        given(interview(id, InterviewStatus.OVERTIME, 0, 0, 2, deadline));
        handler.onDeadline(id, 0);
        verify(repo, never()).markOvertime(any(), any());
        verifyNoInteractions(alerts, notifier, events);
    }

    @Test void terminatedEmailIsQueuedExactlyOnce() {
        given(interview(id, InterviewStatus.EXTENDED, 2, 2, 2, deadline));
        handler.onDeadline(id, 2);
        ArgumentCaptor<Interview> c = ArgumentCaptor.forClass(Interview.class);
        verify(notifier, times(1)).terminated(c.capture());
    }
}
