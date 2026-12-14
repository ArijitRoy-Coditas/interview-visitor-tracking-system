package com.coditas.visitortracker.interview;

public enum InterviewStatus {
    CHECKED_IN, IN_INTERVIEW, OVERTIME, EXTENDED, TERMINATED, EXITED;

    /** Candidate is still inside the building. */
    public boolean live() { return this != EXITED; }
    /** A deadline timer is meaningful in this status. */
    public boolean timed() { return this == CHECKED_IN || this == IN_INTERVIEW || this == EXTENDED; }
}
