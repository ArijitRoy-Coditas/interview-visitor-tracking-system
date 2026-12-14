package com.coditas.visitortracker.audit;

import com.coditas.visitortracker.auth.AuthUser;
import java.util.UUID;

/** Who did something: a logged-in user, the system (timers), or someone using an email link. */
public record Actor(String type, UUID userId, String role, String label) {
    public static Actor user(AuthUser u) { return new Actor("USER", u.id(), u.role().name(), u.name()); }
    public static Actor system(String label) { return new Actor("SYSTEM", null, null, label); }
    public static Actor token(UUID userId, String label) { return new Actor("TOKEN", userId, "INTERVIEWER", label); }
}
