package com.coditas.visitortracker.notification;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

class EmailTemplateServiceTest {
    private static EmailTemplateService service() {
        ClassLoaderTemplateResolver r = new ClassLoaderTemplateResolver();
        r.setPrefix("templates/");
        r.setSuffix(".html");
        r.setTemplateMode(TemplateMode.HTML);
        r.setCharacterEncoding("UTF-8");
        TemplateEngine engine = new SpringTemplateEngine();
        engine.setTemplateResolver(r);
        return new EmailTemplateService(engine);
    }

    private final EmailTemplateService templates = service();

    @Test
    void userSuppliedTextIsHtmlEscapedEverywhereInTheHtmlBody() {
        String evilName = "<script>alert('xss')</script>";
        String evilLine = "Candidate <img src=x onerror=alert(1)> & \"friends\"";
        EmailContent c = EmailContent.of("Subject <b>", "Heading " + evilName, List.of(evilLine), "Open <it>", "https://app.test/ack/abc?x=1&y=2")
                .withFacts(List.of(new String[]{"Candidate", evilName}, new String[]{"Position", "\"><svg onload=alert(1)>"}))
                .withFooter("Footer <i>x</i>");

        String html = templates.html(c);

        assertThat(html).doesNotContain("<script>alert").doesNotContain("<img src=x").doesNotContain("<svg onload").doesNotContain("<i>x</i>");
        assertThat(html).contains("&lt;script&gt;alert(&#39;xss&#39;)&lt;/script&gt;").contains("&lt;img src=x onerror=alert(1)&gt;")
                .contains("&amp;").contains("&quot;friends&quot;").contains("&lt;svg onload=alert(1)&gt;").contains("Open &lt;it&gt;");
        // the one legitimate link is present and attribute-escaped
        assertThat(html).contains("href=\"https://app.test/ack/abc?x=1&amp;y=2\"");
    }

    @Test
    void theButtonAndLinkHintAreOmittedWithoutAUrl() {
        String html = templates.html(new EmailContent("s", "Heading", List.of("line"), List.of(), null, null, null));
        assertThat(html).contains("Heading").contains("line").doesNotContain("<a ").doesNotContain("copy this link");
    }

    @Test
    void plainTextVersionContainsTheLinkAndFacts() {
        EmailContent c = EmailContent.of("s", "Heading", List.of("Line one", "Line two"), "Open it", "https://app.test/x")
                .withFacts(List.<String[]>of(new String[]{"Room", "1A"})).withFooter("bye");
        String text = templates.text(c);
        assertThat(text).startsWith("Heading\n\n").contains("Line one\n\nLine two").contains("Room: 1A").contains("Open it:\nhttps://app.test/x").endsWith("bye\n");
        assertThat(templates.text(new EmailContent("s", "H", List.of(), List.of(), null, null, null))).isEqualTo("H\n\n");
    }

    @Test
    void theLoggingSenderNeverWritesTheBodyOrLinksToTheLog() {
        Logger logger = (Logger) LoggerFactory.getLogger(LoggingEmailSender.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        ch.qos.logback.classic.Level old = logger.getLevel();
        logger.setLevel(ch.qos.logback.classic.Level.DEBUG);
        try {
            String token = "SECRET-TOKEN-" + UUID.randomUUID();
            SendResult r = new LoggingEmailSender().send(new OutgoingEmail("from@x.com", List.of("to@x.com"), List.of(),
                    "Reset your password", "<a href=\"https://app.test/set-password/" + token + "\">go</a>", "https://app.test/set-password/" + token));
            assertThat(r.ok()).isTrue();
            assertThat(appender.list).isNotEmpty();
            for (ILoggingEvent e : appender.list) assertThat(e.getFormattedMessage()).doesNotContain(token).doesNotContain("set-password");
            assertThat(appender.list.get(0).getFormattedMessage()).contains("to@x.com").contains("Reset your password");
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(old);
        }
    }
}
