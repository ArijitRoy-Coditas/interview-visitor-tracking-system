package com.coditas.visitortracker.dashboard;

import com.coditas.visitortracker.auth.AuthUser;
import com.coditas.visitortracker.interview.InterviewCard;
import com.coditas.visitortracker.interview.InterviewCardService;
import com.coditas.visitortracker.settings.SettingsService;
import com.coditas.visitortracker.common.Db;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Snapshots for the lifecycle screens (first slice of Module 08). The frontend keeps them in queries whose key starts
 * with ['live', ...], so Module 07 events patch them.
 */
@RestController
public class DashboardController {
    private final InterviewCardService cards;
    private final SettingsService settings;
    private final Clock clock;

    public DashboardController(InterviewCardService cards, SettingsService settings, Clock clock) {
        this.cards = cards; this.settings = settings; this.clock = clock;
    }

    private static int urgency(InterviewCard c) {
        return switch (c.status()) { case TERMINATED -> 0; case OVERTIME -> 1; case EXTENDED -> 2; default -> 3; };
    }

    /** Guard: everyone still inside, most urgent first (Terminated, Overtime, Extended, then least time left). */
    @GetMapping("/api/guard/interviews")
    public List<InterviewCard> guard() {
        return cards.query("i.status <> 'EXITED'", Map.of(), "").stream()
                .sorted(Comparator.comparingInt(DashboardController::urgency).thenComparing(InterviewCard::deadlineAt)).toList();
    }

    /**
     * Interviewer, own data only. scope=active: everyone of mine still inside (pending acknowledgements are the cards with an
     * OPEN alert); scope=history: exited ones, newest first, optional from/to (company time zone), paged.
     */
    @GetMapping("/api/interviewer/interviews")
    @PreAuthorize("hasRole('INTERVIEWER')")
    public Map<String, Object> mine(@RequestParam(defaultValue = "active") String scope,
                                    @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                                    @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                    @AuthenticationPrincipal AuthUser me) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("me", me.id());
        Map<String, Object> out = new LinkedHashMap<>();
        if (!"history".equals(scope)) {
            List<InterviewCard> items = cards.query("i.interviewer_id = :me AND i.status <> 'EXITED'", params, "").stream()
                    .sorted(Comparator.comparingInt(DashboardController::urgency).thenComparing(InterviewCard::deadlineAt)).toList();
            out.put("items", items);
            out.put("total", items.size());
            return out;
        }
        StringBuilder w = new StringBuilder("i.interviewer_id = :me AND i.status = 'EXITED'");
        var zone = settings.current().companyTimezone();
        if (from != null) { w.append(" AND i.checked_in_at >= :from"); params.put("from", Db.ts(from.atStartOfDay(zone).toInstant())); }
        if (to != null) { w.append(" AND i.checked_in_at < :to"); params.put("to", Db.ts(to.plusDays(1).atStartOfDay(zone).toInstant())); }
        int sz = Math.min(Math.max(size, 1), 100), pg = Math.max(page, 0);
        List<InterviewCard> items = cards.query(w.toString(), params, "ORDER BY i.exited_at DESC LIMIT " + sz + " OFFSET " + (long) pg * sz);
        out.put("items", items);
        out.put("page", pg);
        out.put("size", sz);
        return out;
    }
}
