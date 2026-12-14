package com.coditas.visitortracker.notification;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.auth.AuthService;
import com.coditas.visitortracker.interview.Interview;
import com.coditas.visitortracker.support.IntegrationTestBase;
import com.coditas.visitortracker.timer.handler.DeadlineHandler;
import com.coditas.visitortracker.user.Role;
import com.coditas.visitortracker.user.UserAdminService;
import com.coditas.visitortracker.user.UserRow;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;

/** What really ends up in queued emails and in the logs when user supplied text and one-time tokens are involved. */
class EmailContentSafetyTest extends IntegrationTestBase {
    @Autowired UserAdminService userAdmin;
    @Autowired AuthService auth;
    @Autowired DeadlineHandler deadlines;

    @Test
    void aCandidateNameWithScriptTagsIsEscapedInTheQueuedAlertEmail() {
        UserRow guard = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com");
        UserRow interviewer = createUser(Role.INTERVIEWER, "Ivy Interviewer", "ivy.iv@example.com");
        UUID room = createRoom("Room <b>1A</b>");
        UUID cand = createCandidate("<script>alert('x')</script> Mallory", "9000000001", "m@x.com");
        Interview iv = commands.createCheckedIn(UUID.randomUUID(), cand, "Dev <img src=x onerror=alert(1)>", interviewer.id(), room, 60, true, principal(guard), false);
        clock.freezeAt(iv.deadlineAt().plusSeconds(1));

        deadlines.onDeadline(iv.id(), 0);

        String html = jdbc.sql("SELECT body_html FROM email_outbox WHERE type='OVERTIME_ALERT'").query(String.class).single();
        assertThat(html).doesNotContain("<script>").doesNotContain("<img src=x").doesNotContain("<b>1A</b>");
        assertThat(html).contains("&lt;script&gt;").contains("Mallory");
        String subject = jdbc.sql("SELECT subject FROM email_outbox WHERE type='OVERTIME_ALERT'").query(String.class).single();
        assertThat(subject).contains("Mallory"); // plain-text subjects are not HTML: no escaping needed, and no newline injection possible
        assertThat(subject).doesNotContain("\n").doesNotContain("\r");
    }

    @Test
    void rawOneTimeTokensNeverAppearInTheLogs() {
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        Level old = root.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        root.addAppender(appender);
        root.setLevel(Level.DEBUG);
        try {
            UserRow admin = createUser(Role.ADMIN, "Ada Admin", "ada.min@example.com");
            userAdmin.create("Priya Rao", "priya.rao@example.com", null, Role.INTERVIEWER, Actor.user(principal(admin)), admin.id());
            auth.forgotPassword("ada.min@example.com");
            outboxWorker.runOnce(); // really "sends" both (fake sender)

            List<String> tokens = jdbc.sql("SELECT body_text FROM email_outbox").query(String.class).list().stream().map(t -> {
                Matcher m = Pattern.compile("/set-password/([A-Za-z0-9_-]+)").matcher(t);
                assertThat(m.find()).isTrue();
                return m.group(1);
            }).toList();
            assertThat(tokens).hasSize(2);
            assertThat(mail.delivered()).hasSize(2);

            for (ILoggingEvent e : appender.list) {
                String text = e.getFormattedMessage() + (e.getThrowableProxy() == null ? "" : e.getThrowableProxy().getMessage());
                for (String token : tokens) assertThat(text).as("log line from " + e.getLoggerName()).doesNotContain(token);
                assertThat(text).doesNotContain("set-password");
            }
        } finally {
            root.detachAppender(appender);
            root.setLevel(old);
        }
    }
}
