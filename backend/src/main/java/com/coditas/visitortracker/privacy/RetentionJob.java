package com.coditas.visitortracker.privacy;

import com.coditas.visitortracker.audit.Actor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The nightly purge: once a day at 02:00 company time. The company time zone is a database setting, which a fixed cron
 * expression cannot follow, so this checks once a minute whether the run for the most recent 02:00 has happened yet. The
 * answer is read from the audit log ({@code RETENTION_RUN} with trigger SCHEDULED), so it works after a restart too: an
 * application that was down at 02:00 catches up as soon as it is back. Resumable and idempotent (see RetentionService).
 */
@Component
public class RetentionJob {
    private static final Logger log = LoggerFactory.getLogger(RetentionJob.class);
    private final RetentionService retention;

    public RetentionJob(RetentionService retention) { this.retention = retention; }

    @Scheduled(fixedDelay = 60_000, initialDelay = 45_000)
    public void tick() {
        try {
            if (retention.scheduledRunDone()) return;
            retention.run(Actor.system("Retention job"), "SCHEDULED", false);
        } catch (com.coditas.visitortracker.common.ApiException busy) {
            // a manual run is in progress; the next tick will notice that the scheduled one is still missing
        } catch (Exception e) {
            log.error("Scheduled retention run failed", e);
        }
    }
}
