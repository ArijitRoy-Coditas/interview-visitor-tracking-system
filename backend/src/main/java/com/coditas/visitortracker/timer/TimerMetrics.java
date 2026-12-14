package com.coditas.visitortracker.timer;

import com.coditas.visitortracker.common.events.AlertEvent;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** Counters/gauge from Module 05 §6.6. Visible at /actuator/metrics (Admin only). */
@Component
public class TimerMetrics {
    private final Counter opened, reminders, escalations, exhausted, errors;

    public TimerMetrics(MeterRegistry registry, ReconcileService reconcile) {
        opened = registry.counter("alerts_opened");
        reminders = registry.counter("reminders_sent");
        escalations = registry.counter("escalations");
        exhausted = registry.counter("alerts_exhausted");
        errors = registry.counter("handler_errors");
        Gauge.builder("timers_overdue_count", reconcile, r -> {
            try { var o = r.overdueCounts(); return o.get("deadlines") + o.get("reminders"); } catch (Exception e) { return -1; }
        }).description("Deadlines/reminders past due by more than the reconcile grace period").register(registry);
    }

    public void handlerError() { errors.increment(); }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onAlert(AlertEvent e) {
        switch (e.type()) {
            case OPENED -> opened.increment();
            case REMINDER -> reminders.increment();
            case ESCALATED -> escalations.increment();
            case EXHAUSTED -> exhausted.increment();
            default -> { }
        }
    }
}
