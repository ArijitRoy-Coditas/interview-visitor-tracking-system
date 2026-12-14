package com.coditas.visitortracker.notification;

import jakarta.mail.internet.MimeMessage;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.mail.enabled", havingValue = "true", matchIfMissing = true)
public class SmtpEmailSender implements EmailSender {
    private static final Pattern SMTP_CODE = Pattern.compile("\\b([45]\\d\\d)\\b");
    private final JavaMailSender mailer;

    public SmtpEmailSender(JavaMailSender mailer) { this.mailer = mailer; }

    @Override
    public SendResult send(OutgoingEmail e) {
        try {
            MimeMessage msg = mailer.createMimeMessage();
            MimeMessageHelper h = new MimeMessageHelper(msg, true, "UTF-8");
            h.setFrom(e.from());
            h.setTo(e.to().toArray(new String[0]));
            if (!e.cc().isEmpty()) h.setCc(e.cc().toArray(new String[0]));
            h.setSubject(e.subject());
            h.setText(e.text(), e.html());
            String id = "<" + UUID.randomUUID() + "@visitor-tracker>";
            msg.setHeader("Message-ID", id);
            mailer.send(msg);
            return SendResult.ok(id);
        } catch (Exception ex) {
            String text = rootMessage(ex);
            Matcher m = SMTP_CODE.matcher(text);
            String code = m.find() ? m.group(1) : ex.getClass().getSimpleName();
            boolean permanent = code.startsWith("5");   // 5xx = the mail server says this will never work
            return permanent ? SendResult.permanent(code, text) : SendResult.temporary(code, text);
        }
    }

    private static String rootMessage(Throwable t) {
        Throwable r = t;
        while (r.getCause() != null && r.getCause() != r) r = r.getCause();
        String s = r.getMessage() == null ? r.getClass().getSimpleName() : r.getMessage();
        return s.length() > 500 ? s.substring(0, 500) : s;
    }
}
