package com.coditas.visitortracker.timer;

import com.coditas.visitortracker.common.AppProperties;
import java.time.Clock;
import java.time.Duration;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

@Component("timers")
public class TimerHealthIndicator implements HealthIndicator {
    private final TimerService timers;
    private final ReconcileService reconcile;
    private final AppProperties props;
    private final Clock clock;

    public TimerHealthIndicator(TimerService timers, ReconcileService reconcile, AppProperties props, Clock clock) {
        this.timers = timers; this.reconcile = reconcile; this.props = props; this.clock = clock;
    }

    @Override
    public Health health() {
        String state = timers.schedulerState();
        var last = reconcile.last();
        boolean stale = last != null && Duration.between(last.at(), clock.instant()).toMillis() > props.reconcileIntervalMs() * 4;
        Health.Builder b = "RUNNING".equals(state) && !stale ? Health.up() : Health.down();
        return b.withDetail("scheduler", state).withDetail("lastReconcile", last == null ? "pending" : last.at().toString()).build();
    }
}
