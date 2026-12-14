package com.coditas.visitortracker.interview;

import com.coditas.visitortracker.auth.AuthUser;
import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.user.Role;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Who may see which interview. Anything not allowed looks like "not found" (no information leak). */
@Component
public class InterviewAccess {
    private final InterviewRepository repo;

    public InterviewAccess(InterviewRepository repo) { this.repo = repo; }

    public boolean canView(Interview iv, AuthUser u) {
        return switch (u.role()) {
            case ADMIN -> true;
            case INTERVIEWER -> iv.interviewerId().equals(u.id());
            case GUARD -> iv.status() != InterviewStatus.EXITED;
        };
    }

    public Interview require(UUID id, AuthUser u) {
        Interview iv = repo.find(id).orElseThrow(() -> ApiException.notFound("Interview"));
        if (!canView(iv, u)) throw ApiException.notFound("Interview");
        return iv;
    }
}
