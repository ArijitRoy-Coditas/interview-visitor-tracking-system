package com.coditas.visitortracker.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.support.IntegrationTestBase;
import com.coditas.visitortracker.user.Role;
import com.coditas.visitortracker.user.UserRow;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class SettingsServiceTest extends IntegrationTestBase {
    @Autowired SettingsService service;
    UserRow admin;

    @BeforeEach
    void admin() { admin = createUser(Role.ADMIN, "Ada Admin", "ada.min@example.com"); }

    private void update(Map<String, String> changes) { service.update(changes, Actor.user(principal(admin)), admin.id()); }

    private static Map<String, String> m(String... kv) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) map.put(kv[i], kv[i + 1]);
        return map;
    }

    @Test
    void defaultsAreUsedWhenTheTableIsEmpty() {
        assertThat(count("SELECT count(*) FROM app_settings")).isZero();
        Settings s = service.current();
        assertThat(s.defaultInterviewMinutes()).isEqualTo(60);
        assertThat(s.extensionMinutes()).isEqualTo(15);
        assertThat(s.maxExtensions()).isEqualTo(2);
        assertThat(s.reminderIntervalSeconds()).isEqualTo(60);
        assertThat(s.maxReminders()).isEqualTo(5);
        assertThat(s.escalateAfterReminders()).isEqualTo(3);
        assertThat(s.escalationEmails()).isEmpty();
        assertThat(s.notifyAdminOnTerminate()).isTrue();
        assertThat(s.autoStartMinutes()).isEqualTo(5);
        assertThat(s.eodCloseTime()).isEqualTo(LocalTime.of(23, 30));
        assertThat(s.companyTimezone()).isEqualTo(ZoneId.of("Asia/Kolkata"));
        assertThat(s.roomDoubleBooking()).isEqualTo("WARN");
        assertThat(s.blockRoomDoubleBooking()).isFalse();
        assertThat(s.ackRequiresLogin()).isFalse();
        assertThat(s.retentionDays()).isEqualTo(90);
        assertThat(s.auditRetentionDays()).isEqualTo(365);
        assertThat(s.sessionIdleMinutes()).isEqualTo(60);
        assertThat(service.describeAll()).hasSize(SettingKey.values().length);
    }

    @Test
    void anUnknownKeyAlreadyInTheTableIsIgnored() {
        jdbc.sql("INSERT INTO app_settings (key, value) VALUES ('legacy_thing', 'x')").update();
        assertThat(service.current().maxExtensions()).isEqualTo(2);
        assertThat(service.rawValues()).doesNotContainKey("legacy_thing");
    }

    @Test
    void updateSavesTypedValuesAndAuditsOldAndNew() {
        update(m("max_extensions", "3", "room_double_booking", "BLOCK", "escalation_emails", "hr@x.com, boss@x.com",
                "eod_close_time", "22:15", "company_timezone", "Europe/London"));
        Settings s = service.current();
        assertThat(s.maxExtensions()).isEqualTo(3);
        assertThat(s.blockRoomDoubleBooking()).isTrue();
        assertThat(s.escalationEmails()).containsExactly("hr@x.com", "boss@x.com");
        assertThat(s.eodCloseTime()).isEqualTo(LocalTime.of(22, 15));
        assertThat(s.companyTimezone()).isEqualTo(ZoneId.of("Europe/London"));

        List<Map<String, Object>> rows = audit(AuditAction.SETTING_CHANGED);
        assertThat(rows).hasSize(5);
        Map<String, Object> maxExt = rows.stream().filter(r -> "max_extensions".equals(r.get("entity_id"))).findFirst().orElseThrow();
        assertThat(maxExt.get("entity_type")).isEqualTo("setting");
        assertThat(maxExt.get("actor_user_id")).isEqualTo(admin.id());
        assertThat(maxExt.get("details").toString()).contains("\"old\": \"2\"").contains("\"new\": \"3\"");
        assertThat(jdbc.sql("SELECT updated_by FROM app_settings WHERE key='max_extensions'").query(java.util.UUID.class).single()).isEqualTo(admin.id());
    }

    @Test
    void valuesAreTrimmedAndUnchangedValuesAreNotAudited() {
        update(m("extension_minutes", " 20 ", "max_reminders", "5"));
        assertThat(service.current().extensionMinutes()).isEqualTo(20);
        assertThat(auditCount(AuditAction.SETTING_CHANGED)).isEqualTo(1); // max_reminders=5 is the current value: no entry
        update(m("extension_minutes", "20"));
        assertThat(auditCount(AuditAction.SETTING_CHANGED)).isEqualTo(1);
        update(m("extension_minutes", "25"));
        assertThat(audit(AuditAction.SETTING_CHANGED).get(1).get("details").toString()).contains("\"old\": \"20\"").contains("\"new\": \"25\"");
        assertThat(jdbc.sql("SELECT version FROM app_settings WHERE key='extension_minutes'").query(Long.class).single()).isEqualTo(1L);
    }

    @Test
    void updateIsAllOrNothing() {
        update(m("extension_minutes", "20"));
        int auditBefore = auditCount(AuditAction.SETTING_CHANGED);
        assertThatThrownBy(() -> update(m("extension_minutes", "30", "max_extensions", "99", "room_double_booking", "BLOCK")))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.code()).isEqualTo("VALIDATION_FAILED");
                    assertThat(e.status().value()).isEqualTo(400);
                    assertThat(e.getMessage()).contains("max_extensions");
                });
        assertThat(service.rawValues()).containsEntry("extension_minutes", "20").containsEntry("max_extensions", "2").containsEntry("room_double_booking", "WARN");
        assertThat(count("SELECT count(*) FROM app_settings")).isEqualTo(1);
        assertThat(auditCount(AuditAction.SETTING_CHANGED)).isEqualTo(auditBefore);
    }

    @Test
    void unknownKeysAreRejected() {
        assertThatThrownBy(() -> update(m("not_a_setting", "1")))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getMessage()).contains("not_a_setting").contains("Unknown setting"));
        assertThat(count("SELECT count(*) FROM app_settings")).isZero();
    }

    @Test
    void nullValuesAreRejected() {
        Map<String, String> bad = new LinkedHashMap<>();
        bad.put("extension_minutes", null);
        assertThatThrownBy(() -> update(bad)).isInstanceOf(ApiException.class);
    }

    @Test
    void escalateAfterRemindersMustNotExceedMaxReminders() {
        // alone: default max_reminders is 5
        assertThatThrownBy(() -> update(m("escalate_after_reminders", "6")))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getMessage()).contains("escalate_after_reminders").contains("max_reminders"));
        // equal is allowed
        update(m("escalate_after_reminders", "5"));
        assertThat(service.current().escalateAfterReminders()).isEqualTo(5);
        // lowering max below the stored escalate value is rejected too (cross-field check uses the merged result)
        assertThatThrownBy(() -> update(m("max_reminders", "4")))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getMessage()).contains("escalate_after_reminders"));
        // changing both together is fine
        update(m("max_reminders", "4", "escalate_after_reminders", "2"));
        assertThat(service.current().maxReminders()).isEqualTo(4);
        assertThat(service.current().escalateAfterReminders()).isEqualTo(2);
        // the rejected attempts left no trace
        assertThat(service.rawValues()).containsEntry("max_reminders", "4").containsEntry("escalate_after_reminders", "2");
    }

    @Test
    void theCacheIsInvalidatedByEveryUpdate() {
        assertThat(service.current().extensionMinutes()).isEqualTo(15); // primes the cache
        update(m("extension_minutes", "30"));
        assertThat(service.current().extensionMinutes()).isEqualTo(30); // immediately, no waiting for the TTL
    }

    @Test
    void theCacheExpiresAfterAFewSecondsForChangesMadeBehindItsBack() {
        assertThat(service.current().extensionMinutes()).isEqualTo(15);
        jdbc.sql("INSERT INTO app_settings (key, value) VALUES ('extension_minutes', '40')").update(); // another instance wrote it
        assertThat(service.current().extensionMinutes()).as("still cached").isEqualTo(15);
        clock.advance(Duration.ofSeconds(4));
        assertThat(service.current().extensionMinutes()).isEqualTo(40);
    }

    @Test
    void describeAllExposesValueDefaultAndLimits() {
        update(m("max_extensions", "4"));
        Map<String, Object> d = service.describeAll().stream().filter(x -> "max_extensions".equals(x.get("key"))).findFirst().orElseThrow();
        assertThat(d).containsEntry("type", "INT").containsEntry("value", "4").containsEntry("default", "2").containsEntry("min", 0).containsEntry("max", 5);
        Map<String, Object> e = service.describeAll().stream().filter(x -> "room_double_booking".equals(x.get("key"))).findFirst().orElseThrow();
        assertThat(e.get("allowed")).isEqualTo(List.of("WARN", "BLOCK"));
    }
}
