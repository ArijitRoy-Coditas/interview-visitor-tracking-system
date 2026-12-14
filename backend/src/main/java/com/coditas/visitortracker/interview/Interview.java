package com.coditas.visitortracker.interview;

import java.time.Instant;
import java.util.UUID;

/** One visit of one candidate (a row of the interviews table). Behaviour lives in InterviewStateMachine. */
public record Interview(UUID id, String publicRef, UUID candidateId, String position, UUID interviewerId, UUID roomId,
                        UUID checkedInBy, InterviewStatus status, int allottedMinutes, int maxExtensions, int extensionsUsed,
                        int currentCycleNo, Instant deadlineAt, Instant checkedInAt, Instant startedAt,
                        Instant overtimeStartedAt, Instant terminatedAt, Instant exitedAt, UUID exitedBy, String exitType,
                        String statusAtExit, boolean exitTimeBackdated, boolean leftFlag, String exitNote, long version) {}
