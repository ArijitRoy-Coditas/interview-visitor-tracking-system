package com.coditas.visitortracker.auth;

import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.audit.AuditService;
import com.coditas.visitortracker.common.RateLimiter;
import com.coditas.visitortracker.settings.SettingsService;
import com.coditas.visitortracker.user.UserRow;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService auth;
    private final SettingsService settings;
    private final RateLimiter limiter;
    private final AuditService audit;
    private final TransactionTemplate tx;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final SecurityContextRepository contextRepo = new HttpSessionSecurityContextRepository();

    public AuthController(AuthService auth, SettingsService settings, RateLimiter limiter, AuditService audit, TransactionTemplate tx,
                          org.springframework.context.ApplicationEventPublisher events) {
        this.auth = auth; this.settings = settings; this.limiter = limiter; this.audit = audit; this.tx = tx; this.events = events;
    }

    public record LoginRequest(@NotBlank String email, @NotBlank String password) {}
    public record ChangePassword(@NotBlank String currentPassword, @NotBlank String newPassword) {}
    public record Forgot(@NotBlank String email) {}
    public record Reset(@NotBlank String token, @NotBlank String newPassword) {}

    static Map<String, Object> meBody(AuthUser u) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", u.id());
        m.put("name", u.name());
        m.put("email", u.email());
        m.put("role", u.role());
        m.put("mustChangePassword", u.mustChangePassword());
        return m;
    }

    private void startSession(AuthUser principal, HttpServletRequest req, HttpServletResponse res, boolean newLogin) {
        SecurityContext ctx = SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(new UsernamePasswordAuthenticationToken(principal, null,
                List.of(new SimpleGrantedAuthority("ROLE_" + principal.role().name()))));
        SecurityContextHolder.setContext(ctx);
        HttpSession session = req.getSession(true);
        if (newLogin) {
            req.changeSessionId(); // prevents session fixation
            session = req.getSession(true);
            session.setAttribute(SessionPolicyFilter.LOGIN_AT, System.currentTimeMillis());
            session.setMaxInactiveInterval(settings.current().sessionIdleMinutes() * 60);
        }
        contextRepo.saveContext(ctx, req, res);
    }

    @PostMapping("/login")
    public Map<String, Object> login(@Valid @RequestBody LoginRequest r, HttpServletRequest req, HttpServletResponse res) {
        limiter.check("login:" + req.getRemoteAddr(), 20, 10 * 60_000L);
        UserRow u = auth.authenticate(r.email(), r.password());
        AuthUser principal = AuthService.principal(u);
        startSession(principal, req, res, true);
        return meBody(principal);
    }

    @PostMapping("/logout")
    public Map<String, Object> logout(@AuthenticationPrincipal AuthUser user, HttpServletRequest req) {
        if (user != null) tx.executeWithoutResult(s -> audit.record(AuditAction.LOGOUT, Actor.user(user), "user", user.id(), null, null));
        HttpSession s = req.getSession(false);
        if (s != null) {
            String sid = s.getId();
            s.invalidate();
            events.publishEvent(new SessionEndedEvent(sid)); // closes this browser's live stream
        }
        SecurityContextHolder.clearContext();
        return Map.of("loggedOut", true);
    }

    @GetMapping("/me")
    public Map<String, Object> me(@AuthenticationPrincipal AuthUser user) { return meBody(user); }

    @PostMapping("/change-password")
    public Map<String, Object> change(@Valid @RequestBody ChangePassword r, @AuthenticationPrincipal AuthUser user,
                                      HttpServletRequest req, HttpServletResponse res) {
        auth.changePassword(user.id(), r.currentPassword(), r.newPassword());
        AuthUser updated = new AuthUser(user.id(), user.name(), user.email(), user.role(), false);
        startSession(updated, req, res, false);
        return meBody(updated);
    }

    @PostMapping("/forgot-password")
    public Map<String, Object> forgot(@Valid @RequestBody Forgot r, HttpServletRequest req) {
        limiter.check("forgot:" + req.getRemoteAddr(), 10, 10 * 60_000L);
        auth.forgotPassword(r.email());
        return Map.of("message", "If that email exists, we sent a link.");
    }

    @PostMapping("/reset-password")
    public Map<String, Object> reset(@Valid @RequestBody Reset r, HttpServletRequest req) {
        limiter.check("reset:" + req.getRemoteAddr(), 20, 10 * 60_000L);
        auth.resetPassword(r.token(), r.newPassword());
        return Map.of("message", "Password updated. You can log in now.");
    }
}
