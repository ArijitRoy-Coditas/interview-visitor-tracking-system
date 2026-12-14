package com.coditas.visitortracker.timer;

import com.coditas.visitortracker.timer.handler.AutoStartHandler;
import com.coditas.visitortracker.timer.handler.DeadlineHandler;
import com.coditas.visitortracker.timer.handler.ReminderHandler;
import java.util.UUID;
import org.quartz.JobDataMap;
import org.quartz.JobExecutionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.quartz.QuartzJobBean;

/** Thin Quartz entry point. Failures are logged, not retried by Quartz: the reconcile loop is the retry. */
public class TimerJob extends QuartzJobBean {
    private static final Logger log = LoggerFactory.getLogger(TimerJob.class);
    @Autowired private DeadlineHandler deadline;
    @Autowired private ReminderHandler reminder;
    @Autowired private AutoStartHandler autoStart;
    @Autowired private TimerMetrics metrics;

    @Override
    protected void executeInternal(JobExecutionContext ctx) {
        JobDataMap m = ctx.getMergedJobDataMap();
        String kind = m.getString("kind");
        UUID id = UUID.fromString(m.getString("id"));
        try {
            switch (kind) {
                case TimerService.DEADLINE -> deadline.onDeadline(id, m.getInt("cycle"));
                case TimerService.REMINDER -> reminder.onReminder(id);
                case TimerService.AUTOSTART -> autoStart.onAutoStart(id);
                default -> log.warn("Unknown timer kind {}", kind);
            }
        } catch (Exception e) {
            metrics.handlerError();
            log.error("Timer {} {} failed; the reconcile loop will retry", kind, id, e);
        }
    }
}
