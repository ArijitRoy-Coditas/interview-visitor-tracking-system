package com.coditas.visitortracker.realtime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.stereotype.Component;

/**
 * Every 20 s: (1) comment line so proxies do not close an idle stream, (2) close streams whose login session is gone.
 * Both go around the HTTP filters, and looking a session up does not touch it, so neither extends the login's idle timer.
 */
@Component
public class HeartbeatScheduler {
    private static final Logger log = LoggerFactory.getLogger(HeartbeatScheduler.class);
    private final SseHub hub;
    private final SessionRepository<? extends Session> sessions;

    public HeartbeatScheduler(SseHub hub, SessionRepository<? extends Session> sessions) {
        this.hub = hub;
        this.sessions = sessions;
    }

    @Scheduled(fixedRate = 20_000, initialDelay = 20_000)
    public void ping() {
        try {
            hub.closeDeadSessions(id -> sessions.findById(id) != null);
        } catch (RuntimeException e) {
            log.warn("Session check for live streams failed; will retry", e); // never stop heartbeats because of it
        }
        hub.heartbeat();
    }
}
