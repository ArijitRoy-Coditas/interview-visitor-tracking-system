package com.coditas.visitortracker.alert;

import com.coditas.visitortracker.common.AppProperties;
import com.coditas.visitortracker.common.Texts;
import com.coditas.visitortracker.interview.Interview;
import com.coditas.visitortracker.notification.EmailContent;
import com.coditas.visitortracker.notification.OutboxService;
import com.coditas.visitortracker.settings.Settings;
import com.coditas.visitortracker.settings.SettingsService;
import com.coditas.visitortracker.user.UserRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Builds and queues every alert-related email (Module 06 catalogue). Idempotency keys make repeats harmless. */
@Component
public class AlertNotifier {
    private record Info(String ref, String candidate, String position, String room, UUID interviewerId, String interviewerName,
                        String interviewerEmail, boolean interviewerActive) {}

    private final JdbcClient jdbc;
    private final OutboxService outbox;
    private final AckTokenService tokens;
    private final AppProperties props;
    private final SettingsService settings;
    private final UserRepository users;
    private final Clock clock;

    public AlertNotifier(JdbcClient jdbc, OutboxService outbox, AckTokenService tokens, AppProperties props,
                         SettingsService settings, UserRepository users, Clock clock) {
        this.jdbc = jdbc; this.outbox = outbox; this.tokens = tokens; this.props = props; this.settings = settings;
        this.users = users; this.clock = clock;
    }

    private Info info(UUID interviewId) {
        return jdbc.sql("""
                SELECT i.public_ref, c.full_name, i.position, r.name AS room, u.id AS uid, u.name AS uname, u.email, u.active
                FROM interviews i JOIN candidates c ON c.id = i.candidate_id JOIN rooms r ON r.id = i.room_id
                JOIN users u ON u.id = i.interviewer_id WHERE i.id = :id
                """).param("id", interviewId).query((rs, n) -> new Info(rs.getString("public_ref"), rs.getString("full_name"),
                rs.getString("position"), rs.getString("room"), rs.getObject("uid", UUID.class), rs.getString("uname"),
                rs.getString("email"), rs.getBoolean("active"))).single();
    }

    private List<String> admins() {
        Settings s = settings.current();
        return new ArrayList<>(s.escalationEmails().isEmpty() ? users.activeAdminEmails() : s.escalationEmails());
    }

    private List<String[]> facts(Info i, Interview iv, Instant now) {
        List<String[]> f = new ArrayList<>();
        f.add(new String[]{"Candidate", i.candidate()});
        f.add(new String[]{"Position", i.position()});
        f.add(new String[]{"Room", i.room()});
        f.add(new String[]{"Interviewer", i.interviewerName()});
        f.add(new String[]{"Allotted time", iv.allottedMinutes() + " min" + (iv.extensionsUsed() > 0 ? " + " + iv.extensionsUsed() + " extension(s)" : "")});
        f.add(new String[]{"Over time by", Texts.duration(Duration.between(iv.deadlineAt(), now))});
        return f;
    }

    private String ackLink(UUID alertId) { return props.baseUrl() + "/ack/" + tokens.tokenFor(alertId); }
    private String subjectCore(Info i) { return "Interview over time — " + i.candidate() + ", " + i.room(); }

    /** Email #1 of the cycle. If the interviewer's account is inactive, Admin is told straight away as well. */
    public void alertOpened(Interview iv, OvertimeAlert a) {
        Info i = info(iv.id());
        Instant now = clock.instant();
        EmailContent c = new EmailContent("[Action needed] " + subjectCore(i), "Interview has gone over time",
                List.of("Hello " + Texts.firstName(i.interviewerName()) + ", the allotted time for this interview has ended and the candidate is still inside.",
                        "Please acknowledge so the security desk knows you have seen this. After that the guard can extend the interview if needed."),
                facts(i, iv, now), "Acknowledge", ackLink(a.id()),
                "You will get a reminder every " + a.reminderIntervalSeconds() + " seconds until you acknowledge.");
        outbox.enqueue("OVERTIME_ALERT", "alert:" + a.id() + ":initial", List.of(i.interviewerEmail()), List.of(), iv.id(), a.id(), c);
        if (!i.interviewerActive()) {
            EmailContent ac = new EmailContent("[Action needed] " + subjectCore(i), "Overtime alert for an inactive interviewer",
                    List.of("The assigned interviewer " + i.interviewerName() + " is no longer active, so nobody can acknowledge this alert.",
                            "Please contact the candidate's host and acknowledge on their behalf in the dashboard."),
                    facts(i, iv, now), "Open dashboard", props.baseUrl() + "/admin?interview=" + iv.id(), null);
            outbox.enqueue("ESCALATION", "alert:" + a.id() + ":admin-initial", admins(), List.of(), iv.id(), a.id(), ac);
        }
    }

    public void reminder(Interview iv, OvertimeAlert a, int n) {
        Info i = info(iv.id());
        Instant now = clock.instant();
        EmailContent c = new EmailContent("[Reminder " + n + "/" + a.maxReminders() + "] " + subjectCore(i), "Reminder " + n + " of " + a.maxReminders() + ": please acknowledge",
                List.of("This interview is still over time and has not been acknowledged."),
                facts(i, iv, now), "Acknowledge", ackLink(a.id()), null);
        outbox.enqueue("OVERTIME_REMINDER", "alert:" + a.id() + ":reminder:" + n, List.of(i.interviewerEmail()), List.of(), iv.id(), a.id(), c);
    }

    public void escalation(Interview iv, OvertimeAlert a) {
        Info i = info(iv.id());
        Instant now = clock.instant();
        EmailContent c = new EmailContent("[Escalation] " + subjectCore(i), "Interviewer is not responding",
                List.of(i.interviewerName() + " has not acknowledged the overtime alert after " + a.escalateAfterReminders() + " reminders.",
                        "Please contact them. You can acknowledge on their behalf from the Admin dashboard."),
                facts(i, iv, now), "Open dashboard", props.baseUrl() + "/admin?interview=" + iv.id(), null);
        outbox.enqueue("ESCALATION", "alert:" + a.id() + ":escalation", admins(), List.of(i.interviewerEmail()), iv.id(), a.id(), c);
    }

    public void exhausted(Interview iv, OvertimeAlert a) {
        Info i = info(iv.id());
        Instant now = clock.instant();
        EmailContent c = new EmailContent("[No response] " + subjectCore(i), "No response after all reminders",
                List.of("All " + a.maxReminders() + " reminders were sent to " + i.interviewerName() + " without an answer. Reminders have stopped.",
                        "The guard cannot extend this interview until someone acknowledges it."),
                facts(i, iv, now), "Open dashboard", props.baseUrl() + "/admin?interview=" + iv.id(), null);
        outbox.enqueue("ALERT_EXHAUSTED", "alert:" + a.id() + ":exhausted", admins(), List.of(), iv.id(), a.id(), c);
    }

    /** Last deadline passed: tell the interviewer the candidate must leave now (+ FYI to Admin). */
    public void terminated(Interview iv) {
        Info i = info(iv.id());
        Instant now = clock.instant();
        List<String[]> f = facts(i, iv, now);
        EmailContent c = new EmailContent("[Time is over] " + i.candidate() + " must leave now", "The interview time is over — the candidate must leave now",
                List.of("The maximum interview time (including all extensions) has ended. Please wrap up. Security has been told that the candidate must leave."),
                f, null, null, null);
        outbox.enqueue("TERMINATED_NOTICE", "iv:" + iv.id() + ":terminated", List.of(i.interviewerEmail()), List.of(), iv.id(), null, c);
        if (settings.current().notifyAdminOnTerminate() || !i.interviewerActive()) {
            EmailContent ac = new EmailContent("[FYI] Interview terminated — " + i.candidate() + ", " + i.room(), "Interview terminated",
                    List.of("The maximum time for this interview has ended. The interviewer and the security desk have been notified."),
                    f, "Open dashboard", props.baseUrl() + "/admin?interview=" + iv.id(), null);
            outbox.enqueue("TERMINATED_ADMIN_FYI", "iv:" + iv.id() + ":terminated-admin", admins(), List.of(), iv.id(), null, ac);
        }
    }
}
