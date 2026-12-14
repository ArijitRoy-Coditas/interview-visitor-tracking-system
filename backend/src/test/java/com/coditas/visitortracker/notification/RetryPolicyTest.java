package com.coditas.visitortracker.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RetryPolicyTest {
    @ParameterizedTest
    @ValueSource(strings = {"OVERTIME_ALERT", "OVERTIME_REMINDER", "ESCALATION", "ALERT_EXHAUSTED", "TERMINATED_NOTICE", "TERMINATED_ADMIN_FYI"})
    void timeCriticalTypesAreCritical(String type) { assertThat(RetryPolicy.isCritical(type)).isTrue(); }

    @ParameterizedTest
    @ValueSource(strings = {"USER_INVITE", "PASSWORD_RESET", "ALERT_DELIVERY_FALLBACK", "REPORT", "", "overtime_alert", "XOVERTIME_ALERT", "ESCALATIONS"})
    void everythingElseIsNormal(String type) { assertThat(RetryPolicy.isCritical(type)).isFalse(); }

    @Test
    void criticalEmailsRetryQuickly() {
        assertThat(delays("OVERTIME_ALERT")).containsExactly(Duration.ofSeconds(5), Duration.ofSeconds(15), Duration.ofSeconds(30),
                Duration.ofSeconds(60), Duration.ofSeconds(120), null);
    }

    @Test
    void normalEmailsRetrySlowly() {
        assertThat(delays("USER_INVITE")).containsExactly(Duration.ofMinutes(1), Duration.ofMinutes(5), Duration.ofMinutes(15),
                Duration.ofMinutes(60), Duration.ofMinutes(240), null);
    }

    @Test
    void sixAttemptsIsTheLimitForBothKindsAndBeyondIsStillGiveUp() {
        assertThat(RetryPolicy.MAX_ATTEMPTS).isEqualTo(6);
        for (String type : new String[]{"OVERTIME_REMINDER", "PASSWORD_RESET"}) {
            assertThat(RetryPolicy.nextDelay(type, 5)).isNotNull();
            assertThat(RetryPolicy.nextDelay(type, 6)).isNull();
            assertThat(RetryPolicy.nextDelay(type, 7)).isNull();
            assertThat(RetryPolicy.nextDelay(type, 100)).isNull();
        }
    }

    @Test
    void delaysNeverShrinkAsAttemptsGrow() {
        for (String type : new String[]{"OVERTIME_ALERT", "USER_INVITE"}) {
            Duration prev = Duration.ZERO;
            for (int a = 1; a < RetryPolicy.MAX_ATTEMPTS; a++) {
                Duration d = RetryPolicy.nextDelay(type, a);
                assertThat(d).isGreaterThanOrEqualTo(prev);
                prev = d;
            }
        }
    }

    private static Duration[] delays(String type) {
        Duration[] out = new Duration[6];
        for (int a = 1; a <= 6; a++) out[a - 1] = RetryPolicy.nextDelay(type, a);
        return out;
    }
}
