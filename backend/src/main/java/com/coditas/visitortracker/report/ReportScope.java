package com.coditas.visitortracker.report;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;

/** A validated filter turned into SQL: the WHERE text (alias {@code i} = interviews) and its named parameters. */
public record ReportScope(ReportFilter filter, ZoneId zone, Instant fromUtc, Instant toUtc, String where, Map<String, Object> params) {
    public LocalDate from() { return filter.from(); }
    public LocalDate to() { return filter.to(); }
}
