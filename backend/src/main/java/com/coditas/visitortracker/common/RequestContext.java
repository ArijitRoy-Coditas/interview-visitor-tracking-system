package com.coditas.visitortracker.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Remembers IP / user-agent / request id for the audit log (and logs, without personal data). */
public final class RequestContext {
    public record Info(String ip, String userAgent, String requestId) {}

    private static final ThreadLocal<Info> HOLDER = new ThreadLocal<>();

    private RequestContext() {}

    public static Info get() { return HOLDER.get(); }
    public static String ip() { Info i = HOLDER.get(); return i == null ? null : i.ip(); }
    public static String userAgent() { Info i = HOLDER.get(); return i == null ? null : i.userAgent(); }

    @Component
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public static class RequestContextFilter extends OncePerRequestFilter {
        @Override
        protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                throws ServletException, IOException {
            String rid = UUID.randomUUID().toString().substring(0, 8);
            String ua = req.getHeader("User-Agent");
            if (ua != null && ua.length() > 300) ua = ua.substring(0, 300);
            HOLDER.set(new Info(req.getRemoteAddr(), ua, rid));
            MDC.put("rid", rid);
            res.setHeader("X-Request-Id", rid);
            try {
                chain.doFilter(req, res);
            } finally {
                HOLDER.remove();
                MDC.remove("rid");
            }
        }
    }
}
