package com.coditas.visitortracker.interview;

import java.time.Instant;

/**
 * The rules of an interview's life, as a PURE function (no database, no clock; "now" is passed in).
 * Every row of the transition table in modules/04-interview-lifecycle/spec.md is implemented here and unit-tested.
 */
public final class InterviewStateMachine {

    public sealed interface Command permits DeadlineReached, Extend, Exit, Start {}
    public record DeadlineReached() implements Command {}
    /** @param alertAcknowledged the current alert has been acknowledged by the interviewer (or Admin on behalf) */
    public record Extend(boolean alertAcknowledged) implements Command {}
    public record Exit() implements Command {}
    public record Start() implements Command {}

    public record Decision(boolean allowed, InterviewStatus next, String code, String message) {
        static Decision to(InterviewStatus s) { return new Decision(true, s, null, null); }
        static Decision reject(String code, String msg) { return new Decision(false, null, code, msg); }
    }

    public Decision decide(Interview iv, Command cmd, Instant now) {
        InterviewStatus st = iv.status();
        return switch (cmd) {
            case Start s -> st == InterviewStatus.CHECKED_IN
                    ? Decision.to(InterviewStatus.IN_INTERVIEW)
                    : Decision.reject("INVALID_STATE", "The interview cannot be started from status " + st + ".");

            case Exit e -> st == InterviewStatus.EXITED
                    ? Decision.reject("ALREADY_EXITED", "The candidate has already been marked as exited.")
                    : Decision.to(InterviewStatus.EXITED);

            case DeadlineReached d -> {
                if (st == InterviewStatus.EXITED || st == InterviewStatus.TERMINATED || st == InterviewStatus.OVERTIME)
                    yield Decision.reject("INVALID_STATE", "No deadline is pending in status " + st + ".");
                if (now.isBefore(iv.deadlineAt()))
                    yield Decision.reject("NOT_DUE", "The deadline has not been reached yet.");
                // Extensions left -> overtime alert cycle; none left -> terminated.
                yield iv.extensionsUsed() < iv.maxExtensions()
                        ? Decision.to(InterviewStatus.OVERTIME)
                        : Decision.to(InterviewStatus.TERMINATED);
            }

            case Extend x -> {
                if (st == InterviewStatus.EXITED)
                    yield Decision.reject("ALREADY_EXITED", "The candidate has already been marked as exited.");
                if (st == InterviewStatus.TERMINATED || iv.extensionsUsed() >= iv.maxExtensions())
                    yield Decision.reject("MAX_EXTENSIONS_REACHED", "No extensions are left for this interview.");
                if (st != InterviewStatus.OVERTIME)
                    yield Decision.reject("EXTEND_NOT_ALLOWED", "The interview can only be extended after its time is over.");
                if (!x.alertAcknowledged())
                    yield Decision.reject("EXTEND_NOT_ALLOWED", "The interviewer has not acknowledged the overtime alert yet.");
                yield Decision.to(InterviewStatus.EXTENDED);
            }
        };
    }
}
