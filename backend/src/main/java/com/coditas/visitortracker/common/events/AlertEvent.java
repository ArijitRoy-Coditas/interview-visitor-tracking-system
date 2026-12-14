package com.coditas.visitortracker.common.events;

import java.util.UUID;

public record AlertEvent(UUID interviewId, UUID alertId, Type type) {
    public enum Type { OPENED, REMINDER, ESCALATED, EXHAUSTED, ACKNOWLEDGED }
}
