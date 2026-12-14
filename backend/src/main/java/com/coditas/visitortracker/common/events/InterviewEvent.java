package com.coditas.visitortracker.common.events;

import java.util.UUID;

/** Published (and delivered only after the DB commit) whenever an interview changes. */
public record InterviewEvent(UUID interviewId, Type type) {
    public enum Type { CHECKED_IN, STARTED, OVERTIME, EXTENDED, TERMINATED, EXITED, UPDATED }
}
