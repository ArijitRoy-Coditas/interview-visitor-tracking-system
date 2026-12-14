package com.coditas.visitortracker.settings;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class SettingKeyTest {

    static Stream<SettingKey> intKeys() { return Arrays.stream(SettingKey.values()).filter(k -> k.type() == SettingKey.Type.INT); }

    @ParameterizedTest
    @EnumSource(SettingKey.class)
    void everyDefaultValueIsValid(SettingKey k) { assertThat(k.validate(k.defaultValue())).as(k.key()).isNull(); }

    @ParameterizedTest
    @EnumSource(SettingKey.class)
    void nullIsAlwaysRejected(SettingKey k) { assertThat(k.validate(null)).isEqualTo("A value is required."); }

    @Test
    void keysAreUniqueAndLookupByKeyWorks() {
        assertThat(Arrays.stream(SettingKey.values()).map(SettingKey::key)).doesNotHaveDuplicates();
        for (SettingKey k : SettingKey.values()) assertThat(SettingKey.byKey(k.key())).isSameAs(k);
        assertThat(SettingKey.byKey("nope")).isNull();
    }

    @ParameterizedTest
    @MethodSource("intKeys")
    void integerRangesAreInclusiveAtBothBoundaries(SettingKey k) {
        assertThat(k.validate(String.valueOf(k.min()))).as(k.key() + " min").isNull();
        assertThat(k.validate(String.valueOf(k.max()))).as(k.key() + " max").isNull();
        assertThat(k.validate(String.valueOf(k.min() - 1))).as(k.key() + " below min").isEqualTo("Must be between " + k.min() + " and " + k.max() + ".");
        assertThat(k.validate(String.valueOf(k.max() + 1))).as(k.key() + " above max").isEqualTo("Must be between " + k.min() + " and " + k.max() + ".");
        assertThat(k.validate(" " + k.min() + " ")).as(k.key() + " is trimmed").isNull();
        for (String junk : new String[]{"", "abc", "1.5", "1e3", "--5", "99999999999999"})
            assertThat(k.validate(junk)).as(k.key() + " '" + junk + "'").isEqualTo("Invalid value.");
    }

    @Test
    void theDocumentedRanges() {
        // pins the catalogue to docs / modules/02-settings-and-rooms/spec.md so a silent change is noticed
        assertThat(range(SettingKey.DEFAULT_INTERVIEW_MINUTES)).containsExactly(5, 480, 60);
        assertThat(range(SettingKey.EXTENSION_MINUTES)).containsExactly(1, 60, 15);
        assertThat(range(SettingKey.MAX_EXTENSIONS)).containsExactly(0, 5, 2);
        assertThat(range(SettingKey.REMINDER_INTERVAL_SECONDS)).containsExactly(30, 600, 60);
        assertThat(range(SettingKey.MAX_REMINDERS)).containsExactly(1, 20, 5);
        assertThat(range(SettingKey.ESCALATE_AFTER_REMINDERS)).containsExactly(1, 20, 3);
        assertThat(range(SettingKey.AUTO_START_MINUTES)).containsExactly(0, 60, 5);
        assertThat(range(SettingKey.RETENTION_DAYS)).containsExactly(7, 730, 90);
        assertThat(range(SettingKey.AUDIT_RETENTION_DAYS)).containsExactly(90, 3650, 365);
        assertThat(range(SettingKey.SESSION_IDLE_MINUTES)).containsExactly(5, 720, 60);
    }

    private static Integer[] range(SettingKey k) { return new Integer[]{k.min(), k.max(), Integer.parseInt(k.defaultValue())}; }

    @ParameterizedTest
    @ValueSource(strings = {"true", "false"})
    void booleansAcceptOnlyLowerCaseTrueAndFalse(String v) {
        assertThat(SettingKey.NOTIFY_ADMIN_ON_TERMINATE.validate(v)).isNull();
        assertThat(SettingKey.ACK_REQUIRES_LOGIN.validate(v)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"TRUE", "yes", "1", "", "on"})
    void booleansRejectEverythingElse(String v) { assertThat(SettingKey.NOTIFY_ADMIN_ON_TERMINATE.validate(v)).isEqualTo("Must be true or false."); }

    @Test
    void timeMustBeIsoHourMinute() {
        for (String ok : new String[]{"00:00", "23:59", "23:30", "07:05", "12:00:30"}) assertThat(SettingKey.EOD_CLOSE_TIME.validate(ok)).as(ok).isNull();
        for (String bad : new String[]{"24:00", "23:60", "7:30", "noon", "", "23-30"}) assertThat(SettingKey.EOD_CLOSE_TIME.validate(bad)).as(bad).isEqualTo("Invalid value.");
    }

    @Test
    void timezoneMustBeAKnownZoneId() {
        for (String ok : new String[]{"Asia/Kolkata", "UTC", "Europe/London", "America/New_York"}) assertThat(SettingKey.COMPANY_TIMEZONE.validate(ok)).as(ok).isNull();
        for (String bad : new String[]{"Mars/Phobos", "IST+5", "", "asia/nowhere"}) assertThat(SettingKey.COMPANY_TIMEZONE.validate(bad)).as(bad).isEqualTo("Invalid value.");
    }

    @Test
    void enumAllowsOnlyListedValues() {
        assertThat(SettingKey.ROOM_DOUBLE_BOOKING.allowed()).containsExactly("WARN", "BLOCK");
        assertThat(SettingKey.ROOM_DOUBLE_BOOKING.validate("WARN")).isNull();
        assertThat(SettingKey.ROOM_DOUBLE_BOOKING.validate("BLOCK")).isNull();
        assertThat(SettingKey.ROOM_DOUBLE_BOOKING.validate("block")).isEqualTo("Must be one of [WARN, BLOCK].");
        assertThat(SettingKey.ROOM_DOUBLE_BOOKING.validate("")).isEqualTo("Must be one of [WARN, BLOCK].");
    }

    @Test
    void emailListAcceptsEmptyAndSeparatorsButRejectsBadAddresses() {
        SettingKey k = SettingKey.ESCALATION_EMAILS;
        for (String ok : new String[]{"", "   ", "a@b.co", "a@b.co,c@d.org", "a@b.co; c@d.org", "a@b.co  c@d.org", "first.last+tag@sub.example.com"})
            assertThat(k.validate(ok)).as("'" + ok + "'").isNull();
        assertThat(k.validate("not-an-email")).isEqualTo("'not-an-email' is not a valid email.");
        assertThat(k.validate("a@b.co,broken@")).isEqualTo("'broken@' is not a valid email.");
        assertThat(k.validate("a@b")).isEqualTo("'a@b' is not a valid email.");
        assertThat(k.validate("a b@c.de")).as("a space splits the list; 'a' is not an address").isEqualTo("'a' is not a valid email.");
    }
}
