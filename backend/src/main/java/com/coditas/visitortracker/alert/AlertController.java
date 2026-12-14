package com.coditas.visitortracker.alert;

import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.auth.AuthUser;
import com.coditas.visitortracker.auth.CurrentUser;
import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.common.RateLimiter;
import com.coditas.visitortracker.interview.Interview;
import com.coditas.visitortracker.interview.InterviewAccess;
import com.coditas.visitortracker.interview.InterviewRepository;
import com.coditas.visitortracker.interview.InterviewStatus;
import com.coditas.visitortracker.settings.SettingsService;
import com.coditas.visitortracker.user.Role;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Acknowledgement endpoints. A GET never changes anything (mail scanners and link previewers open links);
 * only an explicit POST acknowledges.
 */
@RestController
public class AlertController {
    public record AckRequest(Boolean all) {}
    public record AdminAckRequest(String note) {}

    private final AlertService alerts;
    private final AckTokenService tokens;
    private final InterviewRepository interviews;
    private final InterviewAccess access;
    private final SettingsService settings;
    private final RateLimiter limiter;
    private final JdbcClient jdbc;
    private final Clock clock;

    public AlertController(AlertService alerts, AckTokenService tokens, InterviewRepository interviews, InterviewAccess access,
                           SettingsService settings, RateLimiter limiter, JdbcClient jdbc, Clock clock) {
        this.alerts = alerts; this.tokens = tokens; this.interviews = interviews; this.access = access;
        this.settings = settings; this.limiter = limiter; this.jdbc = jdbc; this.clock = clock;
    }

    // ---- public, via the emailed link -----------------------------------------------------------------------------

    @GetMapping("/api/public/acks/{token}")
    public Map<String, Object> preview(@PathVariable String token, HttpServletRequest req) {
        limiter.check("ackget:" + req.getRemoteAddr(), 60, 10 * 60_000L);
        OvertimeAlert a = alerts.findByTokenHash(tokens.hash(token)).orElseThrow(() -> ApiException.notFound("Link"));
        Interview iv = interviews.find(a.interviewId()).orElseThrow(() -> ApiException.notFound("Interview"));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("state", state(a, iv));
        m.putAll(summary(iv));
        m.put("others", others(iv));
        return m;
    }

    @PostMapping("/api/public/acks/{token}")
    public Map<String, Object> acknowledgeByLink(@PathVariable String token, @RequestBody(required = false) AckRequest body,
                                                 HttpServletRequest req) {
        limiter.check("ackpost:" + req.getRemoteAddr(), 30, 10 * 60_000L);
        OvertimeAlert a = alerts.findByTokenHash(tokens.hash(token)).orElseThrow(() -> ApiException.notFound("Link"));
        Interview iv = interviews.find(a.interviewId()).orElseThrow(() -> ApiException.notFound("Interview"));
        if (alerts.tokenExpired(a)) return Map.of("result", "EXPIRED");
        UUID interviewerId = iv.interviewerId();
        AuthUser logged = CurrentUser.get().orElse(null);
        if (settings.current().ackRequiresLogin() && (logged == null || !logged.id().equals(interviewerId)))
            return Map.of("result", "LOGIN_REQUIRED");
        String name = jdbc.sql("SELECT name FROM users WHERE id=:id").param("id", interviewerId).query(String.class).single();
        Actor actor = Actor.token(interviewerId, name + " (email link)");

        AlertService.AckOutcome first = alerts.acknowledge(a.id(), "EMAIL_LINK", actor, interviewerId, null);
        int more = 0;
        if (body != null && Boolean.TRUE.equals(body.all())) {
            for (OvertimeAlert other : alerts.openForInterviewer(interviewerId)) {
                if (other.id().equals(a.id())) continue;
                if (alerts.acknowledge(other.id(), "EMAIL_LINK", actor, interviewerId, null).kind() == AlertService.AckKind.ACKNOWLEDGED) more++;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("result", first.kind().name());
        out.put("alsoAcknowledged", more);
        out.putAll(summary(iv));
        return out;
    }

    // ---- logged-in ------------------------------------------------------------------------------------------------

    @PostMapping("/api/interviews/{id}/acknowledge")
    public Map<String, Object> acknowledgeFromDashboard(@PathVariable UUID id, @org.springframework.security.core.annotation.AuthenticationPrincipal AuthUser user) {
        if (user.role() != Role.INTERVIEWER) throw ApiException.forbidden("Only the interviewer can acknowledge.");
        Interview iv = access.require(id, user);
        OvertimeAlert a = alerts.listForInterview(id).stream().filter(x -> x.cycleNo() == iv.currentCycleNo()).findFirst()
                .orElseThrow(() -> ApiException.conflict("NO_ALERT", "There is nothing to acknowledge for this interview."));
        return outcome(alerts.acknowledge(a.id(), "DASHBOARD", Actor.user(user), user.id(), null));
    }

    @PostMapping("/api/admin/alerts/{alertId}/acknowledge")
    public Map<String, Object> acknowledgeOnBehalf(@PathVariable UUID alertId, @RequestBody AdminAckRequest body,
                                                   @org.springframework.security.core.annotation.AuthenticationPrincipal AuthUser admin) {
        if (body == null || body.note() == null || body.note().isBlank())
            throw ApiException.badRequest("NOTE_REQUIRED", "Please say why you are acknowledging on the interviewer's behalf.");
        alerts.find(alertId).orElseThrow(() -> ApiException.notFound("Alert"));
        return outcome(alerts.acknowledge(alertId, "ADMIN_ON_BEHALF", Actor.user(admin), admin.id(), body.note()));
    }

    @GetMapping("/api/interviews/{id}/alerts")
    public List<Map<String, Object>> list(@PathVariable UUID id, @org.springframework.security.core.annotation.AuthenticationPrincipal AuthUser user) {
        access.require(id, user);
        List<Map<String, Object>> out = new ArrayList<>();
        for (OvertimeAlert a : alerts.listForInterview(id)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", a.id());
            m.put("cycleNo", a.cycleNo());
            m.put("status", a.status());
            m.put("openedAt", a.openedAt());
            m.put("closedAt", a.closedAt());
            m.put("closeReason", a.closeReason());
            m.put("remindersSent", a.remindersSent());
            m.put("maxReminders", a.maxReminders());
            m.put("escalatedAt", a.escalatedAt());
            m.put("exhaustedAt", a.exhaustedAt());
            m.put("acknowledgedAt", a.acknowledgedAt());
            m.put("ackMethod", a.ackMethod());
            out.add(m);
        }
        return out;
    }

    // ---- helpers --------------------------------------------------------------------------------------------------

    private Map<String, Object> outcome(AlertService.AckOutcome o) {
        return switch (o.kind()) {
            case ACKNOWLEDGED, ALREADY_ACKNOWLEDGED -> Map.of("result", o.kind().name());
            case OUTDATED -> throw ApiException.conflict("ALERT_OUTDATED", "This alert is no longer current.");
            case EXITED -> throw ApiException.conflict("ALREADY_EXITED", "The candidate has already exited.");
            case TERMINATED -> throw ApiException.conflict("TERMINATED", "The interview was already terminated.");
        };
    }

    private String state(OvertimeAlert a, Interview iv) {
        if (alerts.tokenExpired(a)) return "EXPIRED";
        if (iv.status() == InterviewStatus.EXITED) return "EXITED";
        if (iv.status() == InterviewStatus.TERMINATED) return "TERMINATED";
        if (a.status() == OvertimeAlert.Status.CLOSED || a.cycleNo() != iv.currentCycleNo()) return "OUTDATED";
        if (a.status() == OvertimeAlert.Status.ACKNOWLEDGED) return "ALREADY_ACKNOWLEDGED";
        if (settings.current().ackRequiresLogin()) {
            AuthUser u = CurrentUser.get().orElse(null);
            if (u == null || !u.id().equals(iv.interviewerId())) return "LOGIN_REQUIRED";
        }
        return "OPEN";
    }

    private Map<String, Object> summary(Interview iv) {
        Map<String, Object> m = new LinkedHashMap<>();
        var row = jdbc.sql("""
                SELECT c.full_name, c.purged_at, r.name AS room FROM interviews i JOIN candidates c ON c.id=i.candidate_id
                JOIN rooms r ON r.id=i.room_id WHERE i.id=:id
                """).param("id", iv.id()).query((rs, n) -> new String[]{rs.getString("full_name"),
                rs.getObject("purged_at") == null ? null : "purged", rs.getString("room")}).single();
        m.put("candidateName", row[1] != null || row[0] == null || row[0].isBlank() ? "Purged" : row[0]);
        m.put("room", row[2]);
        m.put("ref", iv.publicRef());
        m.put("overBySeconds", Math.max(0, Duration.between(iv.deadlineAt(), clock.instant()).toSeconds()));
        return m;
    }

    private List<Map<String, Object>> others(Interview current) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (OvertimeAlert o : alerts.openForInterviewer(current.interviewerId())) {
            if (o.interviewId().equals(current.id())) continue;
            interviews.find(o.interviewId()).ifPresent(iv -> out.add(summary(iv)));
        }
        return out;
    }
}
