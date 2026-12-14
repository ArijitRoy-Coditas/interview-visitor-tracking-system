package com.coditas.visitortracker.realtime;

import com.coditas.visitortracker.user.Role;
import java.util.UUID;

public final class AudienceMatcher {
    private AudienceMatcher() {}

    public static boolean matches(Role role, UUID userId, Audience a) {
        return switch (role) {
            case GUARD -> a.guards();
            case ADMIN -> a.admins();
            case INTERVIEWER -> a.interviewerId() != null && a.interviewerId().equals(userId);
        };
    }
}
