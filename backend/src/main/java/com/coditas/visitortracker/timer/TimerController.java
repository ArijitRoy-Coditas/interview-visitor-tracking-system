package com.coditas.visitortracker.timer;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class TimerController {
    private final TimerService timers;
    private final ReconcileService reconcile;

    public TimerController(TimerService timers, ReconcileService reconcile) { this.timers = timers; this.reconcile = reconcile; }

    @GetMapping("/api/admin/system/timers")
    public Map<String, Object> status() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("scheduler", timers.schedulerState());
        m.put("pending", Map.of("deadline", timers.count(TimerService.DEADLINE), "reminder", timers.count(TimerService.REMINDER),
                "autostart", timers.count(TimerService.AUTOSTART)));
        m.put("overdue", reconcile.overdueCounts());
        m.put("lastReconcile", reconcile.last());
        return m;
    }
}
