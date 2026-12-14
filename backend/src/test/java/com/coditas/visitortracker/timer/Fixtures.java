package com.coditas.visitortracker.timer;

import com.coditas.visitortracker.alert.OvertimeAlert;
import com.coditas.visitortracker.interview.Interview;
import com.coditas.visitortracker.interview.InterviewStatus;
import java.time.Instant;
import java.util.UUID;

/** Builders for domain records used by the handler tests. */
public final class Fixtures {
    private Fixtures() {}
    public static final Instant T0 = Instant.parse("2026-01-05T10:00:00Z");

    public static Interview interview(UUID id, InterviewStatus st, int cycle, int used, int max, Instant deadline) {
        return new Interview(id, "IV-1", UUID.randomUUID(), "Dev", UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), st, 60, max, used,
                cycle, deadline, T0.minusSeconds(3600), null, null, null, null, null, null, null, false, false, null, 1L);
    }

    public static OvertimeAlert alert(UUID id, UUID ivId, int cycle, OvertimeAlert.Status st, int sent, int max, Instant next, Instant exhausted) {
        return new OvertimeAlert(id, ivId, cycle, st, T0, null, null, 60, max, 3, sent, next, null, exhausted, null, null, null);
    }
}
