package com.coditas.visitortracker.interview;

import com.coditas.visitortracker.audit.TimelineService;
import com.coditas.visitortracker.auth.AuthUser;
import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.user.Role;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class InterviewController {
    public record ExtendRequest(Integer expectedExtensionsUsed) {}
    public record ForceExitRequest(String note) {}

    private final InterviewCommandService commands;
    private final InterviewCardService cards;
    private final InterviewAccess access;
    private final TimelineService timeline;

    public InterviewController(InterviewCommandService commands, InterviewCardService cards, InterviewAccess access, TimelineService timeline) {
        this.commands = commands; this.cards = cards; this.access = access; this.timeline = timeline;
    }

    private static void requireRole(AuthUser u, Role r) {
        if (u.role() != r) throw ApiException.forbidden("Your role cannot do this.");
    }

    @GetMapping("/api/interviews/{id}")
    public InterviewCard get(@PathVariable UUID id, @AuthenticationPrincipal AuthUser user) {
        access.require(id, user);
        return cards.get(id);
    }

    @GetMapping("/api/interviews/{id}/timeline")
    public List<Map<String, Object>> timeline(@PathVariable UUID id, @AuthenticationPrincipal AuthUser user) {
        access.require(id, user);
        return timeline.forInterview(id);
    }

    @PostMapping("/api/interviews/{id}/start")
    public InterviewCard start(@PathVariable UUID id, @AuthenticationPrincipal AuthUser user) {
        requireRole(user, Role.INTERVIEWER);
        commands.start(id, user);
        return cards.get(id);
    }

    @PostMapping("/api/interviews/{id}/extend")
    public InterviewCard extend(@PathVariable UUID id, @RequestBody(required = false) ExtendRequest body, @AuthenticationPrincipal AuthUser user) {
        requireRole(user, Role.GUARD);
        access.require(id, user);
        commands.extend(id, body == null ? null : body.expectedExtensionsUsed(), user);
        return cards.get(id);
    }

    @PostMapping("/api/interviews/{id}/exit")
    public InterviewCard exit(@PathVariable UUID id, @RequestBody(required = false) InterviewCommandService.ExitRequest body,
                              @AuthenticationPrincipal AuthUser user) {
        requireRole(user, Role.GUARD);
        commands.exit(id, body, user);
        return cards.get(id);
    }

    @PostMapping("/api/interviews/{id}/left-flag")
    public InterviewCard leftFlag(@PathVariable UUID id, @AuthenticationPrincipal AuthUser user) {
        requireRole(user, Role.INTERVIEWER);
        commands.setLeftFlag(id, user);
        return cards.get(id);
    }

    @PostMapping("/api/admin/interviews/{id}/force-exit")
    public InterviewCard forceExit(@PathVariable UUID id, @RequestBody ForceExitRequest body, @AuthenticationPrincipal AuthUser user) {
        commands.forceExit(id, body == null ? null : body.note(), user);
        return cards.get(id);
    }
}
