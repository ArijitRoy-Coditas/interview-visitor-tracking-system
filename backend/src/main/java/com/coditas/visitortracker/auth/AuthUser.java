package com.coditas.visitortracker.auth;

import com.coditas.visitortracker.user.Role;
import java.io.Serializable;
import java.util.UUID;
import org.springframework.security.core.AuthenticatedPrincipal;

/** The logged-in user, stored in the session. Never contains the password hash. */
public record AuthUser(UUID id, String name, String email, Role role, boolean mustChangePassword)
        implements AuthenticatedPrincipal, Serializable {
    @Override public String getName() { return id.toString(); }
    public boolean is(Role r) { return role == r; }
}
