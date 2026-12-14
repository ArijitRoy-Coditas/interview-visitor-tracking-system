package com.coditas.visitortracker.notification;

import java.util.List;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

/** Renders an {@link EmailContent} into HTML (Thymeleaf, auto-escaped) and plain text. */
@Service
public class EmailTemplateService {
    private final TemplateEngine engine;

    public EmailTemplateService(TemplateEngine engine) { this.engine = engine; }

    public String html(EmailContent c) {
        Context ctx = new Context();
        ctx.setVariable("heading", c.heading());
        ctx.setVariable("lines", c.lines());
        ctx.setVariable("facts", c.facts());
        ctx.setVariable("buttonLabel", c.buttonLabel());
        ctx.setVariable("buttonUrl", c.buttonUrl());
        ctx.setVariable("footer", c.footer());
        return engine.process("email/generic", ctx);
    }

    public String text(EmailContent c) {
        StringBuilder sb = new StringBuilder(c.heading()).append("\n\n");
        for (String l : c.lines()) sb.append(l).append("\n\n");
        List<String[]> facts = c.facts();
        for (String[] f : facts) sb.append(f[0]).append(": ").append(f[1]).append("\n");
        if (!facts.isEmpty()) sb.append("\n");
        if (c.buttonUrl() != null) sb.append(c.buttonLabel()).append(":\n").append(c.buttonUrl()).append("\n\n");
        if (c.footer() != null) sb.append(c.footer()).append("\n");
        return sb.toString();
    }
}
