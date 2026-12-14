package com.coditas.visitortracker.realtime;

import com.coditas.visitortracker.common.events.AlertEvent;
import com.coditas.visitortracker.common.events.EmailFailedEvent;
import com.coditas.visitortracker.common.events.InterviewEvent;
import com.coditas.visitortracker.interview.InterviewCard;
import com.coditas.visitortracker.interview.InterviewCardService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Turns domain events into stream events. Listeners run only AFTER the database commit (a rolled-back change is
 * never announced). The payload is always the current {@link InterviewCard}, read at publish time, so a late or
 * duplicate event can never show older data than the database ({@code version} lets the browser ignore stale ones).
 * Bursts of {@code interview.updated} for one interview are merged within {@link #COALESCE_MS}.
 */
@Component
public class RealtimePublisher {
    private static final Logger log = LoggerFactory.getLogger(RealtimePublisher.class);
    static final long COALESCE_MS = 200;

    private final SseHub hub;
    private final InterviewCardService cards;
    private final ObjectMapper json;
    private final Clock clock;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "realtime-coalesce");
        t.setDaemon(true);
        return t;
    });
    private final Map<UUID, Boolean> pendingUpdates = new ConcurrentHashMap<>();

    public RealtimePublisher(SseHub hub, InterviewCardService cards, ObjectMapper json, Clock clock) {
        this.hub = hub; this.cards = cards; this.json = json; this.clock = clock;
    }

    @PreDestroy
    void shutdown() { scheduler.shutdownNow(); }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onInterview(InterviewEvent e) {
        try {
            String name = interviewEventName(e.type());
            if ("interview.updated".equals(name)) {
                if (pendingUpdates.putIfAbsent(e.interviewId(), Boolean.TRUE) == null)
                    scheduler.schedule(() -> {
                        pendingUpdates.remove(e.interviewId()); // before reading: a newer event then schedules another run
                        publishCard(name, e.interviewId());
                    }, COALESCE_MS, TimeUnit.MILLISECONDS);
            } else {
                publishCard(name, e.interviewId());
            }
        } catch (RuntimeException ex) {
            log.warn("Could not publish live update for interview {}", e.interviewId(), ex);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onAlert(AlertEvent e) {
        try {
            publishCard(alertEventName(e.type()), e.interviewId());
        } catch (RuntimeException ex) {
            log.warn("Could not publish live alert update for interview {}", e.interviewId(), ex);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onEmailFailed(EmailFailedEvent e) {
        try {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("emailId", e.emailId());
            p.put("interviewId", e.interviewId());
            p.put("type", e.emailType());
            p.put("serverNow", clock.instant());
            // Guards only care about failures of mail about an interview; invites/resets concern admins only.
            hub.publish("email.failed", json.writeValueAsString(p),
                    e.interviewId() != null ? Audience.guardsAndAdmins() : Audience.adminsOnly());
        } catch (Exception ex) {
            log.warn("Could not publish email.failed", ex);
        }
    }

    private void publishCard(String name, UUID interviewId) {
        try {
            InterviewCard card = cards.find(interviewId).orElse(null);
            if (card == null) return;
            hub.publish(name, json.writeValueAsString(card), Audience.forInterview(card.interviewerId()));
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException ex) {
            log.warn("Could not publish {} for interview {}", name, interviewId, ex);
        }
    }

    static String interviewEventName(InterviewEvent.Type t) {
        return switch (t) {
            case CHECKED_IN -> "interview.created";
            case EXITED -> "interview.exited";
            case TERMINATED -> "interview.terminated";
            case STARTED, OVERTIME, EXTENDED, UPDATED -> "interview.updated";
        };
    }

    static String alertEventName(AlertEvent.Type t) {
        return switch (t) {
            case OPENED -> "alert.opened";
            case REMINDER -> "alert.reminder";
            case ESCALATED -> "alert.escalated";
            case EXHAUSTED -> "alert.exhausted";
            case ACKNOWLEDGED -> "alert.acknowledged";
        };
    }
}
