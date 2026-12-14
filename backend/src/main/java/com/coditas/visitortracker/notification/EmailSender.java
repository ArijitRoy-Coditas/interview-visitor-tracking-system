package com.coditas.visitortracker.notification;

/** Provider abstraction: SMTP today, SES/SendGrid later. Implementations must not throw for delivery problems. */
public interface EmailSender {
    SendResult send(OutgoingEmail email);
}
