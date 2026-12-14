package com.coditas.visitortracker.settings;

import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

/** The catalogue of admin-editable settings (Module 02): key, type, default and valid range. */
public enum SettingKey {
    DEFAULT_INTERVIEW_MINUTES("default_interview_minutes", Type.INT, "60", 5, 480),
    EXTENSION_MINUTES("extension_minutes", Type.INT, "15", 1, 60),
    MAX_EXTENSIONS("max_extensions", Type.INT, "2", 0, 5),
    REMINDER_INTERVAL_SECONDS("reminder_interval_seconds", Type.INT, "60", 30, 600),
    MAX_REMINDERS("max_reminders", Type.INT, "5", 1, 20),
    ESCALATE_AFTER_REMINDERS("escalate_after_reminders", Type.INT, "3", 1, 20),
    ESCALATION_EMAILS("escalation_emails", Type.EMAILS, "", 0, 0),
    NOTIFY_ADMIN_ON_TERMINATE("notify_admin_on_terminate", Type.BOOL, "true", 0, 0),
    AUTO_START_MINUTES("auto_start_minutes", Type.INT, "5", 0, 60),
    EOD_CLOSE_TIME("eod_close_time", Type.TIME, "23:30", 0, 0),
    COMPANY_TIMEZONE("company_timezone", Type.TZ, "Asia/Kolkata", 0, 0),
    ROOM_DOUBLE_BOOKING("room_double_booking", Type.ENUM, "WARN", 0, 0, "WARN", "BLOCK"),
    ACK_REQUIRES_LOGIN("ack_requires_login", Type.BOOL, "false", 0, 0),
    RETENTION_DAYS("retention_days", Type.INT, "90", 7, 730),
    AUDIT_RETENTION_DAYS("audit_retention_days", Type.INT, "365", 90, 3650),
    SESSION_IDLE_MINUTES("session_idle_minutes", Type.INT, "60", 5, 720);

    public enum Type { INT, BOOL, TIME, TZ, ENUM, EMAILS }

    private final String key;
    private final Type type;
    private final String defaultValue;
    private final int min;
    private final int max;
    private final List<String> allowed;

    SettingKey(String key, Type type, String def, int min, int max, String... allowed) {
        this.key = key; this.type = type; this.defaultValue = def; this.min = min; this.max = max; this.allowed = List.of(allowed);
    }

    public String key() { return key; }
    public Type type() { return type; }
    public String defaultValue() { return defaultValue; }
    public int min() { return min; }
    public int max() { return max; }
    public List<String> allowed() { return allowed; }

    public static SettingKey byKey(String k) {
        for (SettingKey s : values()) if (s.key.equals(k)) return s;
        return null;
    }

    /** Returns an error message, or null if the value is valid. */
    public String validate(String value) {
        if (value == null) return "A value is required.";
        String v = value.trim();
        try {
            switch (type) {
                case INT -> {
                    int n = Integer.parseInt(v);
                    if (n < min || n > max) return "Must be between " + min + " and " + max + ".";
                }
                case BOOL -> { if (!v.equals("true") && !v.equals("false")) return "Must be true or false."; }
                case TIME -> LocalTime.parse(v);
                case TZ -> ZoneId.of(v);
                case ENUM -> { if (!allowed.contains(v)) return "Must be one of " + allowed + "."; }
                case EMAILS -> {
                    if (!v.isEmpty()) for (String e : v.split("[,;\\s]+")) {
                        if (!e.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) return "'" + e + "' is not a valid email.";
                    }
                }
            }
        } catch (RuntimeException e) {
            return "Invalid value.";
        }
        return null;
    }
}
