package com.coditas.visitortracker.settings;

import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

/** Typed, immutable snapshot of all settings. Other modules never parse strings. */
public record Settings(
        int defaultInterviewMinutes, int extensionMinutes, int maxExtensions,
        int reminderIntervalSeconds, int maxReminders, int escalateAfterReminders,
        List<String> escalationEmails, boolean notifyAdminOnTerminate, int autoStartMinutes,
        LocalTime eodCloseTime, ZoneId companyTimezone, String roomDoubleBooking,
        boolean ackRequiresLogin, int retentionDays, int auditRetentionDays, int sessionIdleMinutes) {

    public boolean blockRoomDoubleBooking() { return "BLOCK".equals(roomDoubleBooking); }
}
