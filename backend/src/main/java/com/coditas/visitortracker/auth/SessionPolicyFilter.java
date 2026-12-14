package com.coditas.visitortracker.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Two session rules: (1) absolute session length of 12 hours, (2) a user who must change the password
 * can only use /api/auth/* until they do.
 */
public class SessionPolicyFilter extends OncePerRequestFilter {
    static final String LOGIN_AT = "loginAt";
    private static final long ABSOLUTE_MS = 12L * 3600 * 1000;
    private final ObjectMapper json;

    public SessionPolicyFilter(ObjectMapper json) { this.json = json; }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        var user = CurrentUser.get();
        if (user.isPresent()) {
            HttpSession s = req.getSession(false);
            Object at = s == null ? null : s.getAttribute(LOGIN_AT);
            if (s != null && at instanceof Long l && System.currentTimeMillis() - l > ABSOLUTE_MS) {
                s.invalidate();
                reject(res, 401, "SESSION_EXPIRED", "Your session has expired. Please log in again.");
                return;
            }
            String path = req.getRequestURI();
            if (user.get().mustChangePassword() && !path.startsWith("/api/auth/")) {
                reject(res, 403, "PASSWORD_CHANGE_REQUIRED", "Please change your password first.");
                return;
            }
        }
        chain.doFilter(req, res);
    }

    private void reject(HttpServletResponse res, int status, String code, String msg) throws IOException {
        res.setStatus(status);
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        json.writeValue(res.getOutputStream(), Map.of("status", status, "code", code, "message", msg));
    }
}
