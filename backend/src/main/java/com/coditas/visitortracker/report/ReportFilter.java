package com.coditas.visitortracker.report;

import java.time.LocalDate;
import java.util.UUID;

/** The filters every report and the export share. from/to are inclusive check-in dates in the company time zone. */
public record ReportFilter(LocalDate from, LocalDate to, UUID interviewerId, UUID roomId, String status, String position) {
    public static final int MAX_DAYS = 366;
}
