package com.coditas.visitortracker.interview;

import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.common.Db;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Read side: one SQL join builds the cards used by every dashboard. */
@Service
public class InterviewCardService {
    private static final String SELECT = """
            SELECT i.*, c.full_name, c.purged_at, c.photo_key, r.name AS room_name, u.name AS interviewer_name,
                   a.id AS a_id, a.status AS a_status, a.opened_at AS a_opened, a.reminders_sent AS a_sent, a.max_reminders AS a_max,
                   a.escalated_at AS a_esc, a.exhausted_at AS a_exh, a.acknowledged_at AS a_ack, a.ack_method AS a_method,
                   EXISTS (SELECT 1 FROM email_outbox o WHERE o.alert_id = a.id AND o.status = 'FAILED' AND o.type IN ('OVERTIME_ALERT','OVERTIME_REMINDER')) AS a_email_failed
            FROM interviews i
            JOIN candidates c ON c.id = i.candidate_id
            JOIN rooms r ON r.id = i.room_id
            JOIN users u ON u.id = i.interviewer_id
            LEFT JOIN overtime_alerts a ON a.interview_id = i.id AND a.cycle_no = i.current_cycle_no
            """;

    private final JdbcClient jdbc;
    private final Clock clock;

    public InterviewCardService(JdbcClient jdbc, Clock clock) { this.jdbc = jdbc; this.clock = clock; }

    public Optional<InterviewCard> find(UUID id) {
        return jdbc.sql(SELECT + " WHERE i.id = :id").param("id", id).query(mapper(clock.instant())).optional();
    }

    public InterviewCard get(UUID id) { return find(id).orElseThrow(() -> ApiException.notFound("Interview")); }

    /** @param where SQL condition on alias i/c/r/u/a (never user input); @param tail e.g. "ORDER BY i.checked_in_at DESC LIMIT 50" */
    public List<InterviewCard> query(String where, Map<String, Object> params, String tail) {
        var spec = jdbc.sql(SELECT + (where == null || where.isBlank() ? "" : " WHERE " + where) + " " + (tail == null ? "" : tail));
        for (var e : params.entrySet()) spec = spec.param(e.getKey(), e.getValue());
        return spec.query(mapper(clock.instant())).list();
    }

    private RowMapper<InterviewCard> mapper(Instant now) {
        return (rs, n) -> {
            InterviewStatus st = InterviewStatus.valueOf(rs.getString("status"));
            int used = rs.getInt("extensions_used"), max = rs.getInt("max_extensions");
            UUID alertId = Db.uuid(rs, "a_id");
            InterviewCard.AlertInfo alert = alertId == null ? null : new InterviewCard.AlertInfo(alertId, rs.getString("a_status"),
                    Db.instant(rs, "a_opened"), rs.getInt("a_sent"), rs.getInt("a_max"), Db.instant(rs, "a_esc"),
                    Db.instant(rs, "a_exh"), Db.instant(rs, "a_ack"), rs.getString("a_method"), rs.getBoolean("a_email_failed"));
            boolean acked = alert != null && "ACKNOWLEDGED".equals(alert.status());
            boolean can = st == InterviewStatus.OVERTIME && acked && used < max;
            String reason = null;
            if (!can) {
                reason = switch (st) {
                    case EXITED -> "The candidate has already exited.";
                    case TERMINATED -> "No extensions are left. The candidate must leave.";
                    case OVERTIME -> used >= max ? "No extensions are left."
                            : "Waiting for the interviewer to acknowledge the alert.";
                    default -> "An extension is possible only after the allotted time is over.";
                };
            }
            boolean purged = rs.getObject("purged_at") != null;
            String name = purged || rs.getString("full_name") == null || rs.getString("full_name").isBlank() ? "Purged" : rs.getString("full_name");
            UUID id = Db.uuid(rs, "id");
            String photo = !purged && rs.getString("photo_key") != null ? "/api/interviews/" + id + "/photo" : null;
            return new InterviewCard(id, rs.getString("public_ref"), name, rs.getString("position"), Db.uuid(rs, "interviewer_id"),
                    rs.getString("interviewer_name"), Db.uuid(rs, "room_id"), rs.getString("room_name"), st,
                    rs.getInt("allotted_minutes"), used, max, rs.getInt("current_cycle_no"), Db.instant(rs, "deadline_at"),
                    Db.instant(rs, "checked_in_at"), Db.instant(rs, "started_at"), Db.instant(rs, "overtime_started_at"),
                    Db.instant(rs, "terminated_at"), Db.instant(rs, "exited_at"), rs.getString("exit_type"),
                    rs.getBoolean("exit_time_backdated"), rs.getBoolean("left_flag"), can, reason, alert, photo, now, rs.getLong("version"));
        };
    }
}
