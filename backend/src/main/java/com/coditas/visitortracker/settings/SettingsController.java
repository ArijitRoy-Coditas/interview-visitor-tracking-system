package com.coditas.visitortracker.settings;

import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.auth.AuthUser;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SettingsController {
    private final SettingsService settings;

    public SettingsController(SettingsService settings) { this.settings = settings; }

    @GetMapping("/api/admin/settings")
    @PreAuthorize("hasRole('ADMIN')")
    public List<Map<String, Object>> all() { return settings.describeAll(); }

    public record UpdateRequest(Map<String, String> values) {}

    @PutMapping("/api/admin/settings")
    @PreAuthorize("hasRole('ADMIN')")
    public List<Map<String, Object>> update(@RequestBody UpdateRequest req, @AuthenticationPrincipal AuthUser admin) {
        settings.update(req.values() == null ? Map.of() : req.values(), Actor.user(admin), admin.id());
        return settings.describeAll();
    }

    /** Only what the UI needs (no secrets, no business rules a guard doesn't need). */
    @GetMapping("/api/settings/public")
    public Map<String, Object> publicSettings() {
        Settings s = settings.current();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("defaultInterviewMinutes", s.defaultInterviewMinutes());
        m.put("extensionMinutes", s.extensionMinutes());
        m.put("maxExtensions", s.maxExtensions());
        m.put("companyTimezone", s.companyTimezone().getId());
        m.put("roomDoubleBooking", s.roomDoubleBooking());
        m.put("retentionDays", s.retentionDays());
        m.put("reminderIntervalSeconds", s.reminderIntervalSeconds());
        m.put("maxReminders", s.maxReminders());
        return m;
    }
}
