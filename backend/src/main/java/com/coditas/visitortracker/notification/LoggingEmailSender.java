package com.coditas.visitortracker.notification;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Dev/test sender: logs instead of sending (never logs the body, it contains links). */
@Component
@ConditionalOnProperty(name = "app.mail.enabled", havingValue = "false")
public class LoggingEmailSender implements EmailSender {
    private static final Logger log = LoggerFactory.getLogger(LoggingEmailSender.class);

    @Override
    public SendResult send(OutgoingEmail e) {
        log.info("[email disabled] to={} subject={}", e.to(), e.subject());
        return SendResult.ok("log-" + UUID.randomUUID());
    }
}
