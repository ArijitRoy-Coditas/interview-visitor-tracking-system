package com.coditas.visitortracker.notification;

import java.time.Duration;

/** When to retry a failed email. Alert-type emails retry fast; others slowly. */
public final class RetryPolicy {
    public static final int MAX_ATTEMPTS = 6;
    private static final Duration[] CRITICAL = {Duration.ofSeconds(5), Duration.ofSeconds(15), Duration.ofSeconds(30),
            Duration.ofSeconds(60), Duration.ofSeconds(120)};
    private static final Duration[] NORMAL = {Duration.ofMinutes(1), Duration.ofMinutes(5), Duration.ofMinutes(15),
            Duration.ofMinutes(60), Duration.ofMinutes(240)};

    private RetryPolicy() {}

    public static boolean isCritical(String type) {
        return type.startsWith("OVERTIME_") || type.equals("ESCALATION") || type.equals("ALERT_EXHAUSTED") || type.startsWith("TERMINATED_");
    }

    /** @param attemptsMade number of attempts already made (1 after the first try). Returns null = give up. */
    public static Duration nextDelay(String type, int attemptsMade) {
        if (attemptsMade >= MAX_ATTEMPTS) return null;
        Duration[] table = isCritical(type) ? CRITICAL : NORMAL;
        return table[Math.min(attemptsMade - 1, table.length - 1)];
    }
}
