package com.coditas.visitortracker.alert;

import java.time.Instant;
import java.util.UUID;

/** One alert per interview per deadline cycle (cycle 0 = first deadline, 1 = after the 1st extension, ...). */
public record OvertimeAlert(UUID id, UUID interviewId, int cycleNo, Status status, Instant openedAt, Instant closedAt,
                            String closeReason, int reminderIntervalSeconds, int maxReminders, int escalateAfterReminders,
                            int remindersSent, Instant nextReminderAt, Instant escalatedAt, Instant exhaustedAt,
                            Instant acknowledgedAt, UUID acknowledgedBy, String ackMethod) {
    public enum Status { OPEN, ACKNOWLEDGED, CLOSED }
}
