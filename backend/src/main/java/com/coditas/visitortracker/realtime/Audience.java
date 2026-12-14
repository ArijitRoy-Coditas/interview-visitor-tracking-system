package com.coditas.visitortracker.realtime;

import java.util.UUID;

/** Who may receive an event. Decided by the server only; a client cannot ask for more. */
public record Audience(boolean guards, boolean admins, UUID interviewerId) {
    /** Guards, Admins and the one interviewer the interview is assigned to. */
    public static Audience forInterview(UUID interviewerId) { return new Audience(true, true, interviewerId); }
    public static Audience adminsOnly() { return new Audience(false, true, null); }
    public static Audience guardsAndAdmins() { return new Audience(true, true, null); }
}
