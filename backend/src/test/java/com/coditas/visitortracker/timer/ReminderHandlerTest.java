package com.coditas.visitortracker.timer;

import static com.coditas.visitortracker.timer.Fixtures.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.coditas.visitortracker.alert.AlertService;
import com.coditas.visitortracker.alert.OvertimeAlert;
import com.coditas.visitortracker.interview.Interview;
import com.coditas.visitortracker.interview.InterviewRepository;
import com.coditas.visitortracker.interview.InterviewStatus;
import com.coditas.visitortracker.timer.handler.ReminderHandler;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ReminderHandlerTest {
    InterviewRepository repo = mock(InterviewRepository.class);
    AlertService alerts = mock(AlertService.class);
    TimerService timers = mock(TimerService.class);
    UUID ivId = UUID.randomUUID(), alertId = UUID.randomUUID();
    Instant due = T0.plusSeconds(60);

    ReminderHandler at(Instant now) { return new ReminderHandler(repo, alerts, timers, Clock.fixed(now, ZoneOffset.UTC)); }

    Interview given(InterviewStatus st, OvertimeAlert a) {
        Interview iv = interview(ivId, st, a == null ? 0 : a.cycleNo(), 0, 2, T0);
        when(repo.lock(ivId)).thenReturn(Optional.of(iv));
        when(alerts.find(alertId)).thenReturn(Optional.ofNullable(a));
        when(alerts.lockById(alertId)).thenReturn(Optional.ofNullable(a));
        return iv;
    }

    OvertimeAlert alert(OvertimeAlert.Status st, int sent, Instant next, Instant exhausted) {
        return Fixtures.alert(alertId, ivId, 0, st, sent, 5, next, exhausted);
    }

    @Test void dueReminderIsRecorded() {
        OvertimeAlert a = alert(OvertimeAlert.Status.OPEN, 0, due, null);
        Interview iv = given(InterviewStatus.OVERTIME, a);
        at(due).onReminder(alertId);
        verify(alerts).recordReminder(iv, a, due);
        verify(alerts, never()).markExhausted(any(), any(), any());
    }

    @Test void unknownAlertIsIgnored() {
        when(alerts.find(alertId)).thenReturn(Optional.empty());
        at(due).onReminder(alertId);
        verify(alerts, never()).recordReminder(any(), any(), any());
    }

    @Test void acknowledgedAlertGetsNoReminder() {
        given(InterviewStatus.OVERTIME, alert(OvertimeAlert.Status.ACKNOWLEDGED, 1, null, null));
        at(due).onReminder(alertId);
        verify(alerts, never()).recordReminder(any(), any(), any());
        verify(alerts, never()).markExhausted(any(), any(), any());
    }

    @Test void closedAlertGetsNoReminder() {
        given(InterviewStatus.EXTENDED, alert(OvertimeAlert.Status.CLOSED, 1, due, null));
        at(due).onReminder(alertId);
        verify(alerts, never()).recordReminder(any(), any(), any());
    }

    @Test void exitedInterviewGetsNoReminder() {
        given(InterviewStatus.EXITED, alert(OvertimeAlert.Status.OPEN, 1, due, null));
        at(due).onReminder(alertId);
        verify(alerts, never()).recordReminder(any(), any(), any());
        verify(alerts, never()).lockById(any());
    }

    @Test void terminatedInterviewGetsNoReminder() {
        given(InterviewStatus.TERMINATED, alert(OvertimeAlert.Status.OPEN, 1, due, null));
        at(due).onReminder(alertId);
        verify(alerts, never()).recordReminder(any(), any(), any());
    }

    @Test void firedEarlyIsRescheduled() {
        given(InterviewStatus.OVERTIME, alert(OvertimeAlert.Status.OPEN, 1, due, null));
        at(due.minusSeconds(30)).onReminder(alertId);
        verify(timers).scheduleReminder(alertId, due);
        verify(alerts, never()).recordReminder(any(), any(), any());
    }

    @Test void lastReminderIsStillSentAndExhaustionComesOneIntervalLater() {
        OvertimeAlert a = alert(OvertimeAlert.Status.OPEN, 4, due, null); // 4 of 5 sent -> 5th still goes out
        Interview iv = given(InterviewStatus.OVERTIME, a);
        at(due).onReminder(alertId);
        verify(alerts).recordReminder(iv, a, due);
        verify(alerts, never()).markExhausted(any(), any(), any());
    }

    @Test void allRemindersSentThenExhausted() {
        OvertimeAlert a = alert(OvertimeAlert.Status.OPEN, 5, due, null);
        Interview iv = given(InterviewStatus.OVERTIME, a);
        at(due).onReminder(alertId);
        verify(alerts).markExhausted(iv, a, due);
        verify(alerts, never()).recordReminder(any(), any(), any());
    }

    @Test void alreadyExhaustedIsNotExhaustedAgain() {
        given(InterviewStatus.OVERTIME, alert(OvertimeAlert.Status.OPEN, 5, due, T0.plusSeconds(10)));
        at(due).onReminder(alertId);
        verify(alerts, never()).markExhausted(any(), any(), any());
    }

    @Test void alertOfAnOlderCycleIsIgnored() {
        OvertimeAlert a = Fixtures.alert(alertId, ivId, 0, OvertimeAlert.Status.OPEN, 1, 5, due, null);
        Interview iv = interview(ivId, InterviewStatus.OVERTIME, 1, 1, 2, T0); // interview is already in cycle 1
        when(repo.lock(ivId)).thenReturn(Optional.of(iv));
        when(alerts.find(alertId)).thenReturn(Optional.of(a));
        when(alerts.lockById(alertId)).thenReturn(Optional.of(a));
        at(due).onReminder(alertId);
        verify(alerts, never()).recordReminder(any(), any(), any());
    }

    @Test void catchUpAfterDowntimeSendsExactlyOneReminder() { // overdue by many intervals: one call -> one reminder
        OvertimeAlert a = alert(OvertimeAlert.Status.OPEN, 1, due, null);
        Interview iv = given(InterviewStatus.OVERTIME, a);
        at(due.plusSeconds(600)).onReminder(alertId);
        verify(alerts, times(1)).recordReminder(any(), any(), any());
    }
}
