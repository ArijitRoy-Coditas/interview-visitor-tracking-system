package com.coditas.visitortracker.audit;

import com.coditas.visitortracker.common.Db;
import com.coditas.visitortracker.settings.SettingsService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Turns audit rows of one interview into plain-language lines ("14:03 - Acknowledged by P. Mehta via email link"). */
@Service
public class TimelineService {
    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final SettingsService settings;

    public TimelineService(JdbcClient jdbc, ObjectMapper json, SettingsService settings) {
        this.jdbc = jdbc;
        this.json = json;
        this.settings = settings;
    }

    public List<Map<String, Object>> forInterview(UUID interviewId) {
        ZoneId zone = settings.current().companyTimezone();
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("dd MMM HH:mm:ss").withZone(zone);
        return jdbc.sql("""
                SELECT occurred_at, actor_label, actor_type, action, details::text AS details
                FROM audit_log WHERE interview_id = :id ORDER BY occurred_at, id
                """).param("id", interviewId).query((rs, n) -> {
            Instant at = Db.instant(rs, "occurred_at");
            JsonNode d = null;
            try { String s = rs.getString("details"); if (s != null) d = json.readTree(s); } catch (Exception ignored) { }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("at", at);
            m.put("time", fmt.format(at));
            m.put("action", rs.getString("action"));
            m.put("actor", rs.getString("actor_label"));
            m.put("text", sentence(rs.getString("action"), rs.getString("actor_label"), rs.getString("actor_type"), d));
            return m;
        }).list();
    }

    private static String s(JsonNode d, String k) { return d != null && d.hasNonNull(k) ? d.get(k).asText() : ""; }

    static String sentence(String action, String actor, String actorType, JsonNode d) {
        return switch (action) {
            case "CHECKED_IN" -> "Checked in at the gate by " + actor;
            case "ROOM_CONFLICT_CONFIRMED" -> "Guard confirmed the room already had an interview";
            case "STARTED" -> "Interview started (" + (actorType.equals("SYSTEM") ? "automatically" : "by " + actor) + ")";
            case "OVERTIME_STARTED" -> "Time is over - overtime alert opened (cycle " + s(d, "cycle") + ")";
            case "ALERT_OPENED" -> "Alert opened for the interviewer";
            case "REMINDER_SENT" -> "Reminder " + s(d, "n") + " sent to the interviewer";
            case "ESCALATED" -> "No answer - escalated to Admin/HR";
            case "ALERT_EXHAUSTED" -> "No answer after all reminders - contact HR";
            case "ACKNOWLEDGED" -> "Acknowledged by " + actor + " (" + s(d, "method").toLowerCase().replace('_', ' ') + ")";
            case "EXTENDED" -> "Extended by " + actor + " (" + s(d, "extensionNo") + "/" + s(d, "max") + ")";
            case "TERMINATED" -> "Terminated - the candidate must leave now";
            case "EXITED" -> "Marked as exited by " + actor + (s(d, "backdated").equals("true") ? " (time back-dated)" : "");
            case "EXIT_BACKDATED" -> "Exit time entered by guard was earlier than now";
            case "AUTO_CLOSED" -> "Closed automatically at end of day";
            case "ADMIN_FORCED_EXIT" -> "Closed by Admin " + actor + ": " + s(d, "note");
            case "LEFT_FLAG_SET" -> "Interviewer reports the candidate already left";
            case "EMAIL_QUEUED" -> "Email queued (" + s(d, "type") + ")";
            case "EMAIL_SENT" -> "Email sent (" + s(d, "type") + ")";
            case "EMAIL_FAILED" -> "Email FAILED (" + s(d, "type") + ")";
            case "EMAIL_RESENT" -> "Email re-sent by " + actor;
            case "TIMER_RECONCILED" -> "Missed timer recovered by the safety net";
            case "CANDIDATE_ERASED" -> "Candidate data erased";
            case "DATA_PURGED" -> "Candidate data purged (retention)";
            default -> action.toLowerCase().replace('_', ' ');
        };
    }
}
