package com.coditas.visitortracker.settings;

import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.audit.AuditService;
import com.coditas.visitortracker.common.ApiException;
import java.time.Clock;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SettingsService {
    private static final long CACHE_MS = 3000;

    private final JdbcClient jdbc;
    private final AuditService audit;
    private final Clock clock;
    private volatile Settings cached;
    private volatile long cachedAt;

    public SettingsService(JdbcClient jdbc, AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
    }

    /** Current settings (cached for a few seconds; invalidated on every change). */
    public Settings current() {
        Settings c = cached;
        if (c == null || clock.millis() - cachedAt > CACHE_MS) {
            c = build(rawValues());
            cached = c;
            cachedAt = clock.millis();
        }
        return c;
    }

    public Map<String, String> rawValues() {
        Map<String, String> m = new HashMap<>();
        for (SettingKey k : SettingKey.values()) m.put(k.key(), k.defaultValue());
        jdbc.sql("SELECT key, value FROM app_settings").query((rs, n) -> {
            if (SettingKey.byKey(rs.getString(1)) != null) m.put(rs.getString(1), rs.getString(2));
            return null;
        }).list();
        return m;
    }

    private static Settings build(Map<String, String> m) {
        java.util.function.Function<SettingKey, String> g = k -> m.get(k.key()).trim();
        String emails = g.apply(SettingKey.ESCALATION_EMAILS);
        List<String> esc = emails.isEmpty() ? List.of() : new ArrayList<>(Arrays.asList(emails.split("[,;\\s]+")));
        return new Settings(
                Integer.parseInt(g.apply(SettingKey.DEFAULT_INTERVIEW_MINUTES)),
                Integer.parseInt(g.apply(SettingKey.EXTENSION_MINUTES)),
                Integer.parseInt(g.apply(SettingKey.MAX_EXTENSIONS)),
                Integer.parseInt(g.apply(SettingKey.REMINDER_INTERVAL_SECONDS)),
                Integer.parseInt(g.apply(SettingKey.MAX_REMINDERS)),
                Integer.parseInt(g.apply(SettingKey.ESCALATE_AFTER_REMINDERS)),
                esc,
                Boolean.parseBoolean(g.apply(SettingKey.NOTIFY_ADMIN_ON_TERMINATE)),
                Integer.parseInt(g.apply(SettingKey.AUTO_START_MINUTES)),
                LocalTime.parse(g.apply(SettingKey.EOD_CLOSE_TIME)),
                ZoneId.of(g.apply(SettingKey.COMPANY_TIMEZONE)),
                g.apply(SettingKey.ROOM_DOUBLE_BOOKING),
                Boolean.parseBoolean(g.apply(SettingKey.ACK_REQUIRES_LOGIN)),
                Integer.parseInt(g.apply(SettingKey.RETENTION_DAYS)),
                Integer.parseInt(g.apply(SettingKey.AUDIT_RETENTION_DAYS)),
                Integer.parseInt(g.apply(SettingKey.SESSION_IDLE_MINUTES)));
    }

    /** Descriptions for the admin screen. */
    public List<Map<String, Object>> describeAll() {
        Map<String, String> raw = rawValues();
        List<Map<String, Object>> out = new ArrayList<>();
        for (SettingKey k : SettingKey.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", k.key());
            m.put("type", k.type().name());
            m.put("value", raw.get(k.key()));
            m.put("default", k.defaultValue());
            if (k.type() == SettingKey.Type.INT) { m.put("min", k.min()); m.put("max", k.max()); }
            if (k.type() == SettingKey.Type.ENUM) m.put("allowed", k.allowed());
            out.add(m);
        }
        return out;
    }

    /** Validates all values together (including cross-field rules) and saves them. Nothing is saved if anything is invalid. */
    @Transactional
    public void update(Map<String, String> changes, Actor actor, java.util.UUID actorId) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        Map<String, String> merged = rawValues();
        for (Map.Entry<String, String> e : changes.entrySet()) {
            SettingKey k = SettingKey.byKey(e.getKey());
            if (k == null) { fieldErrors.put(e.getKey(), "Unknown setting."); continue; }
            String err = k.validate(e.getValue());
            if (err != null) fieldErrors.put(e.getKey(), err); else merged.put(k.key(), e.getValue().trim());
        }
        if (fieldErrors.isEmpty()) {
            int max = Integer.parseInt(merged.get("max_reminders"));
            int esc = Integer.parseInt(merged.get("escalate_after_reminders"));
            if (esc > max) fieldErrors.put("escalate_after_reminders", "Must not be greater than max_reminders (" + max + ").");
        }
        if (!fieldErrors.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
                    "Some settings are invalid: " + fieldErrors);
        }
        Map<String, String> before = rawValues();
        for (Map.Entry<String, String> e : changes.entrySet()) {
            String newV = e.getValue().trim();
            String oldV = before.get(e.getKey());
            if (newV.equals(oldV)) continue;
            jdbc.sql("""
                    INSERT INTO app_settings (key, value, updated_by, updated_at) VALUES (:k, :v, :u, now())
                    ON CONFLICT (key) DO UPDATE SET value = :v, updated_by = :u, updated_at = now(), version = app_settings.version + 1
                    """).param("k", e.getKey()).param("v", newV).param("u", actorId).update();
            audit.record(AuditAction.SETTING_CHANGED, actor, "setting", e.getKey(), null, Map.of("old", oldV, "new", newV));
        }
        cached = null;
    }
}
