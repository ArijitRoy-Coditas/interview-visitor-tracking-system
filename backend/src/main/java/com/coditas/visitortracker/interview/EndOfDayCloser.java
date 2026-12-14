package com.coditas.visitortracker.interview;

import com.coditas.visitortracker.settings.Settings;
import com.coditas.visitortracker.settings.SettingsService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZonedDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Guard forgot to mark exit? Everything still open that was checked in before the most recent end-of-day
 * boundary (default 23:30 company time) is closed as AUTO_CLOSED and shows up in Admin "needs review".
 * State-based (not a one-shot cron), so it also works after a restart.
 */
@Component
public class EndOfDayCloser {
    private static final Logger log = LoggerFactory.getLogger(EndOfDayCloser.class);
    private final InterviewRepository repo;
    private final InterviewCommandService commands;
    private final SettingsService settings;
    private final Clock clock;

    public EndOfDayCloser(InterviewRepository repo, InterviewCommandService commands, SettingsService settings, Clock clock) {
        this.repo = repo; this.commands = commands; this.settings = settings; this.clock = clock;
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 20_000)
    public void run() {
        try { closeOverdue(); } catch (Exception e) { log.error("End-of-day close failed", e); }
    }

    public int closeOverdue() {
        Settings s = settings.current();
        ZonedDateTime now = clock.instant().atZone(s.companyTimezone());
        ZonedDateTime boundary = now.toLocalDate().atTime(s.eodCloseTime()).atZone(s.companyTimezone());
        if (boundary.isAfter(now)) boundary = boundary.minusDays(1);
        Instant b = boundary.toInstant();
        int n = 0;
        for (var id : repo.openIdsCheckedInBefore(b)) {
            try { commands.autoClose(id, b); n++; } catch (Exception e) { log.error("Could not auto-close {}", id, e); }
        }
        if (n > 0) log.info("End-of-day close: {} interview(s) closed", n);
        return n;
    }
}
