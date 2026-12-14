package com.coditas.visitortracker.interview;

import java.time.Instant;
import java.util.UUID;

/** Everything a dashboard card needs, in one object. Same shape for REST responses and live (SSE) updates. */
public record InterviewCard(UUID id, String ref, String candidateName, String position, UUID interviewerId, String interviewerName,
                            UUID roomId, String roomName, InterviewStatus status, int allottedMinutes, int extensionsUsed,
                            int maxExtensions, int currentCycleNo, Instant deadlineAt, Instant checkedInAt, Instant startedAt,
                            Instant overtimeStartedAt, Instant terminatedAt, Instant exitedAt, String exitType,
                            boolean exitTimeBackdated, boolean leftFlag, boolean canExtend, String extendBlockedReason,
                            AlertInfo alert, String photoUrl, Instant serverNow, long version) {

    public record AlertInfo(UUID id, String status, Instant openedAt, int remindersSent, int maxReminders, Instant escalatedAt,
                            Instant exhaustedAt, Instant acknowledgedAt, String ackMethod,
                           boolean emailFailed) {}
}
